package com.nikonst.app.connection

import com.nikonst.app.data.AppPreferences
import com.nikonst.app.protocol.AccessMode
import com.nikonst.app.protocol.CameraAccessException
import com.nikonst.app.protocol.CameraMedia
import com.nikonst.app.protocol.MediaListing
import com.nikonst.app.protocol.NikonCameraClient
import com.nikonst.app.protocol.PairingPrompt
import com.nikonst.app.protocol.PtpDataResult
import com.nikonst.app.protocol.PtpInitFailException
import com.nikonst.app.protocol.PtpIpConnection
import com.nikonst.app.protocol.PtpLinkException
import com.nikonst.app.protocol.PtpRc
import com.nikonst.app.protocol.PtpSessionOpenException
import com.nikonst.app.protocol.PtpTimeoutException
import com.nikonst.app.transfer.TransferCamera
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress

/**
 * Owns the single camera session: discovery endpoint -> PTP/IP handshake -> host pairing -> media listing,
 * plus reconnect and the TransferCamera operations. All PTP traffic is serialized by the transport lock.
 */
class CameraSessionManager(
    private val scope: CoroutineScope,
    private val prefs: AppPreferences,
    private val log: (String) -> Unit = {},
) : TransferCamera {
    companion object {
        private const val HOST_REG_SETTLE_MS = 8_500L
        private const val PAIR_EVENT_TIMEOUT_MS = 8_000L
    }

    private val _state = MutableStateFlow<CameraState>(CameraState.Idle)
    val state: StateFlow<CameraState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val connectMutex = Mutex()

    @Volatile private var activeTransport: PtpIpConnection? = null
    @Volatile private var activeClient: NikonCameraClient? = null
    @Volatile private var currentEndpoint: CameraEndpoint? = null
    @Volatile private var manualDisconnect = false
    @Volatile private var pairingPrompt: PairingPrompt? = null
    @Volatile private var pairingLatch: CompletableDeferred<Unit>? = null
    @Volatile private var currentCameraKey: String = ""
    private var autoReconnectJob: Job? = null

    val lastEndpoint: CameraEndpoint? get() = currentEndpoint
    val client: NikonCameraClient? get() = activeClient

    // ---------------------------------------------------------------- connect

    suspend fun connect(endpoint: CameraEndpoint, manualPairing: Boolean = false) {
        connectMutex.withLock { connectLocked(endpoint, manualPairing) }
    }

    private suspend fun connectLocked(endpoint: CameraEndpoint, manualPairing: Boolean) {
        autoReconnectJob?.cancel()
        manualDisconnect = false
        closeActiveTransport(graceful = true)
        pairingPrompt = null
        pairingLatch = null
        _state.value = CameraState.Connecting("正在连接 ${endpoint.host}:${endpoint.port}…")
        var pairFirst = manualPairing
        var retriedAfterAccessDenied = false

        try {
            while (true) {
                val transport = openTransport(endpoint)
                val client = NikonCameraClient(transport, log)
                val cameraKey = AppPreferences.bytesToHex(transport.cameraGuid)
                activeTransport = transport
                activeClient = client
                currentCameraKey = cameraKey
                currentEndpoint = endpoint

                val needProbe = pairFirst || !prefs.isCameraPaired(cameraKey)
                if (needProbe) {
                    // 0x952B must be the first operation after OpenSession on a fresh session.
                    val probe = withContext(Dispatchers.IO) { client.probePairing() }
                    if (probe.available && probe.prompt != null) {
                        pairingLatch = CompletableDeferred()
                        pairingPrompt = probe.prompt
                        activeTransport = transport
                        activeClient = client
                        _state.value = CameraState.PairingRequired(transport.cameraName, probe.prompt)
                        return
                    }
                }
                try {
                    _state.value = CameraState.Connecting("正在读取相机存储卡…")
                    val info = withContext(Dispatchers.IO) { client.loadDeviceInfo() }
                    val listing = withContext(Dispatchers.IO) { client.listMedia() }
                    finishConnected(transport, client, endpoint, info, listing, cameraKey, listing.mode)
                    return
                } catch (e: CameraAccessException) {
                    closeActiveTransport(graceful = false)
                    if (!needProbe && !retriedAfterAccessDenied) {
                        retriedAfterAccessDenied = true
                        pairFirst = true
                        _state.value = CameraState.Connecting("需要先配对，正在重新建立会话…")
                        continue
                    }
                    throw e
                }
            }
        } catch (e: CancellationException) {
            closeActiveTransport(graceful = false)
            throw e
        } catch (e: Exception) {
            closeActiveTransport(graceful = false)
            _state.value = failureFor(e)
        }
    }

    private fun failureFor(e: Exception): CameraState.Failed = when (e) {
        is PtpInitFailException -> if (e.reason == 1) {
            CameraState.Failed(
                message = "这台相机已绑定其他设备，拒绝了本机连接",
                hint = "请在相机上进入 网络菜单 → 连接到计算机（连接到 PC）→ 删除原配置文件并重新创建，让相机连接本机热点后再试。",
                retryable = true,
                needsReset = true,
            )
        } else {
            CameraState.Failed("相机拒绝连接（${e.message}）", hint = "请确认相机处于「连接到计算机」的主机配置/等待连接画面后重试。", retryable = true)
        }
        is CameraAccessException -> CameraState.Failed(
            message = e.message ?: "相机拒绝了媒体访问",
            hint = "请确认相机处于「连接到计算机 / 连接到 PC」模式并已加入本机热点；如果相机屏幕正在等待配对，请点击「重新配对」。",
            retryable = true,
        )
        is PtpTimeoutException -> CameraState.Failed(
            message = "连接相机超时（${e.message}）",
            hint = "请确认相机已连接本机热点，并停留在「网络 → 连接到计算机」的等待连接画面。",
            retryable = true,
        )
        is PtpLinkException -> CameraState.Failed(
            message = "无法连接相机：${e.message}",
            hint = "请确认相机和手机在同一热点、相机端口 15740 可达后重试。",
            retryable = true,
        )
        else -> CameraState.Failed(
            message = "连接失败：${e.message ?: e.javaClass.simpleName}",
            hint = "请检查热点与相机连接状态后重试。",
            retryable = true,
        )
    }

    private suspend fun openTransport(endpoint: CameraEndpoint): PtpIpConnection = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        for (attempt in 0 until 2) {
            val local = endpoint.localAddress?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
            lateinit var created: PtpIpConnection
            created = PtpIpConnection(
                host = endpoint.host,
                port = endpoint.port,
                localAddress = local,
                guid = prefs.hostGuid(),
                hostName = prefs.hostName,
                eventSettleMs = if (attempt > 0) 650L else 0L,
                log = log,
                onEvent = { event -> if (event.code == 0x4008) pairingLatch?.complete(Unit) },
                onLinkLost = { error -> handleLinkLost(created, error) },
            )
            try {
                created.open()
                return@withContext created
            } catch (e: PtpSessionOpenException) {
                runCatching { created.close(false) }
                lastError = e
                if (e.code != PtpRc.SESSION_ALREADY_OPEN) throw e
                // Stale session on the camera: retry once with another random session id (created by open()).
            } catch (e: Throwable) {
                runCatching { created.close(false) }
                throw e
            }
        }
        throw lastError ?: PtpLinkException("无法打开相机会话")
    }

    private fun finishConnected(
        transport: PtpIpConnection,
        client: NikonCameraClient,
        endpoint: CameraEndpoint,
        info: com.nikonst.app.protocol.CameraDeviceInfo?,
        listing: MediaListing,
        cameraKey: String,
        mode: AccessMode,
    ) {
        activeTransport = transport
        activeClient = client
        currentCameraKey = cameraKey
        pairingPrompt = null
        pairingLatch = null
        manualDisconnect = false
        if (mode != AccessMode.UNKNOWN) prefs.markCameraPaired(cameraKey)
        val name = info?.displayModel?.takeIf { it.isNotBlank() } ?: transport.cameraName
        val resolved = endpoint.copy(displayName = name)
        currentEndpoint = resolved
        prefs.saveLastEndpoint(resolved, name)
        _state.value = CameraState.Connected(
            cameraName = name,
            info = info,
            mode = mode,
            listing = listing,
            endpoint = resolved,
            cameraKey = cameraKey,
        )
    }

    private fun closeActiveTransport(graceful: Boolean) {
        val t = activeTransport
        activeTransport = null
        activeClient = null
        if (t != null) runCatching { t.close(graceful) }
    }

    // ---------------------------------------------------------------- pairing

    /** Confirms host pairing. For EnterCode prompts [input] must match the camera's numeric code. */
    suspend fun confirmPairing(input: String?): Boolean = connectMutex.withLock {
        val transport = activeTransport
        val client = activeClient
        val prompt = pairingPrompt
        if (transport == null || client == null || prompt == null) return@withLock false
        if (prompt is PairingPrompt.EnterCode && input?.trim() != prompt.code) return@withLock false

        val cameraKey = AppPreferences.bytesToHex(transport.cameraGuid)
        val endpoint = currentEndpoint ?: CameraEndpoint(transport.host, transport.port).also { currentEndpoint = it }

        try {
            if (prompt is PairingPrompt.EnterCode) {
                _state.value = CameraState.PairingConfirming("正在向相机确认配对…")
            } else {
                _state.value = CameraState.PairingConfirming("相机正在应用主机配置（约 9 秒），请保持相机开机…")
                delay(HOST_REG_SETTLE_MS)
                _state.value = CameraState.PairingConfirming("正在向相机确认配对…")
            }
            var code = withContext(Dispatchers.IO) { client.confirmPairing() }
            if (prompt is PairingPrompt.CameraConfirm) {
                var retries = 0
                while (code != PtpRc.OK && retries < 2) {
                    delay(1_500)
                    retries++
                    code = withContext(Dispatchers.IO) { client.confirmPairing() }
                }
            }
            if (code != PtpRc.OK) {
                closeActiveTransport(graceful = false)
                pairingPrompt = null
                pairingLatch = null
                _state.value = CameraState.Failed(
                    message = "相机未接受配对确认（${PtpRc.describe(code)}）",
                    hint = "请让相机停留在「连接到计算机 / 连接到 PC」的主机配置向导画面，然后重新搜索连接。",
                    retryable = true,
                )
                return@withLock false
            }
            if (prompt is PairingPrompt.EnterCode) {
                _state.value = CameraState.PairingConfirming("请在相机屏幕上按 OK 确认本机，确认后会自动继续…")
                val latch = pairingLatch
                withTimeoutOrNull(PAIR_EVENT_TIMEOUT_MS) { latch?.await() }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            closeActiveTransport(graceful = false)
            pairingPrompt = null
            pairingLatch = null
            _state.value = CameraState.Failed(
                message = "配对确认失败：${e.message ?: "连接中断"}",
                hint = "请确认相机仍连接本机热点，然后重新连接。",
                retryable = true,
            )
            return@withLock false
        }

        prefs.markCameraPaired(cameraKey)
        pairingPrompt = null
        pairingLatch = null
        _state.value = CameraState.PairingConfirming("配对已确认，正在重新连接相机…")
        closeActiveTransport(graceful = false)
        _state.value = CameraState.Reconnecting("配对成功，等待相机网络恢复…")
        val ok = reconnectInternalLocked(
            endpoint = endpoint,
            cameraKey = cameraKey,
            previousListing = null,
            previousMode = AccessMode.UNKNOWN,
            attempts = 12,
            delays = listOf(1_200L, 1_500L, 1_500L, 1_500L, 2_000L, 2_000L, 2_000L, 2_000L, 2_000L, 2_500L, 2_500L),
            loadFullListing = true,
        )
        if (!ok) {
            _state.value = CameraState.Failed(
                message = "配对已完成，但重新连接相机超时",
                hint = "相机可能仍在重启网络。请确认相机屏幕显示连接完成后点击重试。",
                retryable = true,
            )
        }
        return@withLock ok
    }

    fun cancelPairing() {
        pairingPrompt = null
        pairingLatch = null
        closeActiveTransport(graceful = false)
        _state.value = CameraState.Idle
    }

    // ---------------------------------------------------------------- reconnect / link loss

    private fun handleLinkLost(lost: PtpIpConnection, error: Throwable) {
        if (manualDisconnect || activeTransport !== lost) return
        autoReconnectJob?.cancel()
        autoReconnectJob = scope.launch {
            connectMutex.withLock {
                if (manualDisconnect || activeTransport !== lost) return@withLock
                if (pairingPrompt != null) {
                    closeActiveTransport(graceful = false)
                    pairingPrompt = null
                    pairingLatch = null
                    _state.value = CameraState.Failed(
                        message = "配对过程中连接中断", hint = "请确认相机仍连接本机热点，然后重新连接。", retryable = true,
                    )
                    return@withLock
                }
                val endpoint = currentEndpoint ?: return@withLock
                val previous = _state.value as? CameraState.Connected
                _state.value = CameraState.Reconnecting("连接中断，正在自动重连相机…")
                val ok = reconnectInternalLocked(
                    endpoint = endpoint,
                    cameraKey = currentCameraKey,
                    previousListing = previous?.listing,
                    previousMode = previous?.mode ?: AccessMode.UNKNOWN,
                    attempts = 4,
                    delays = listOf(600L, 1_200L, 2_000L, 3_000L),
                    loadFullListing = previous?.listing == null,
                )
                if (!ok && activeTransport == null) {
                    _state.value = CameraState.Failed(
                        message = "与相机的连接已断开（${error.message ?: "链路中断"}）",
                        hint = "请确认相机仍连接本机热点，然后点击重试。",
                        retryable = true,
                    )
                }
            }
        }
    }

    private suspend fun reconnectInternalLocked(
        endpoint: CameraEndpoint,
        cameraKey: String,
        previousListing: MediaListing?,
        previousMode: AccessMode,
        attempts: Int,
        delays: List<Long>,
        loadFullListing: Boolean,
    ): Boolean {
        var lastError: Throwable? = null
        for (i in 0 until attempts) {
            if (manualDisconnect) return false
            try {
                val transport = openTransport(endpoint)
                val client = NikonCameraClient(transport, log)
                activeTransport = transport
                activeClient = client
                val info = withContext(Dispatchers.IO) { client.loadDeviceInfo() }
                val listing: MediaListing
                val mode: AccessMode
                if (loadFullListing || previousListing == null) {
                    val fresh = withContext(Dispatchers.IO) { client.listMedia() }
                    listing = fresh
                    mode = fresh.mode
                } else {
                    listing = previousListing
                    mode = if (previousMode != AccessMode.UNKNOWN) previousMode else client.mode
                    client.restoreMode(mode)
                }
                finishConnected(transport, client, endpoint, info, listing, cameraKey, mode)
                return true
            } catch (e: CancellationException) {
                closeActiveTransport(graceful = false)
                throw e
            } catch (e: Exception) {
                lastError = e
                closeActiveTransport(graceful = false)
                if (i < attempts - 1) {
                    val wait = delays.getOrElse(i) { delays.lastOrNull() ?: 1_500L }
                    try {
                        delay(wait)
                    } catch (e: CancellationException) {
                        throw e
                    }
                }
            }
        }
        log("重连失败：${lastError?.message}")
        return false
    }

    override suspend fun reconnectForTransfer(): Boolean {
        if (activeTransport?.isOpen == true && activeClient != null) return true
        if (manualDisconnect) return false
        return connectMutex.withLock {
            if (activeTransport?.isOpen == true && activeClient != null) return@withLock true
            if (manualDisconnect) return@withLock false
            val endpoint = currentEndpoint ?: return@withLock false
            val previous = _state.value as? CameraState.Connected
            autoReconnectJob?.cancel()
            _state.value = CameraState.Reconnecting("正在重连相机并恢复传输…")
            val ok = reconnectInternalLocked(
                endpoint = endpoint,
                cameraKey = currentCameraKey,
                previousListing = previous?.listing,
                previousMode = previous?.mode ?: AccessMode.UNKNOWN,
                attempts = 4,
                delays = listOf(500L, 1_000L, 1_800L, 2_500L),
                loadFullListing = previous?.listing == null,
            )
            if (!ok) {
                _state.value = CameraState.Failed(
                    message = "无法重新连接相机",
                    hint = "已下载的部分会保留。请确认相机仍连接本机热点，然后点击重试。",
                    retryable = true,
                )
            }
            ok
        }
    }

    fun disconnect() {
        manualDisconnect = true
        autoReconnectJob?.cancel()
        pairingPrompt = null
        pairingLatch = null
        closeActiveTransport(graceful = true)
        _state.value = CameraState.Idle
    }

    fun forgetCurrentPairing() {
        if (currentCameraKey.isNotBlank()) prefs.forgetPairedCamera(currentCameraKey)
    }

    // ---------------------------------------------------------------- data operations

    suspend fun refreshMedia() {
        val client = activeClient ?: return
        val current = _state.value as? CameraState.Connected ?: return
        _state.value = current.copy(refreshing = true)
        try {
            val listing = withContext(Dispatchers.IO) { client.listMedia() }
            val latest = _state.value as? CameraState.Connected
            if (latest != null && activeClient === client) {
                _state.value = latest.copy(listing = listing, mode = client.mode, refreshing = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: CameraAccessException) {
            val latest = _state.value as? CameraState.Connected
            if (latest != null) _state.value = latest.copy(refreshing = false)
            _messages.tryEmit("刷新失败：${e.message}")
        } catch (e: Exception) {
            val latest = _state.value as? CameraState.Connected
            if (latest != null) _state.value = latest.copy(refreshing = false)
            if (e !is PtpLinkException && e !is PtpTimeoutException) {
                _messages.tryEmit("刷新失败：${e.message ?: "相机无响应"}")
            }
        }
    }

    suspend fun fetchThumbnail(media: CameraMedia): ByteArray? = withContext(Dispatchers.IO) {
        val client = activeClient ?: return@withContext null
        try {
            client.getThumbnail(media)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchPreview(media: CameraMedia): ByteArray? = withContext(Dispatchers.IO) {
        val client = activeClient ?: return@withContext null
        try {
            client.getPreview(media)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun emitMessage(message: String) {
        _messages.tryEmit(message)
    }

    // ---------------------------------------------------------------- TransferCamera

    override fun currentMode(): AccessMode = activeClient?.mode ?: AccessMode.UNKNOWN

    override fun isConnected(): Boolean = activeTransport?.isOpen == true && activeClient != null

    override suspend fun fetchPartial(media: CameraMedia, offset: Long, length: Int, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
        withContext(Dispatchers.IO) {
            val client = activeClient ?: throw PtpLinkException("相机未连接")
            client.fetchPartialObject(media.handle, offset, length, timeoutMs, onData)
        }

    override suspend fun fetchNikonEx(media: CameraMedia, offset: Long, length: Int, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
        withContext(Dispatchers.IO) {
            val client = activeClient ?: throw PtpLinkException("相机未连接")
            client.fetchNikonPartialEx(media.handle, offset, length, timeoutMs, onData)
        }

    override suspend fun fetchWhole(media: CameraMedia, timeoutMs: Int, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
        withContext(Dispatchers.IO) {
            val client = activeClient ?: throw PtpLinkException("相机未连接")
            client.fetchWholeObject(media.handle, timeoutMs, onData)
        }
}
