package com.nikonst.app.connection

import com.nikonst.app.data.AppPreferences
import com.nikonst.app.protocol.AccessMode
import com.nikonst.app.protocol.CameraAccessException
import com.nikonst.app.protocol.CameraDeviceInfo
import com.nikonst.app.protocol.CameraMedia
import com.nikonst.app.protocol.DirectPreviewParser
import com.nikonst.app.protocol.ExifReader
import com.nikonst.app.protocol.MediaKind
import com.nikonst.app.protocol.MediaListing
import com.nikonst.app.protocol.NikonCameraClient
import com.nikonst.app.protocol.PairingPrompt
import com.nikonst.app.protocol.PhotoExif
import com.nikonst.app.protocol.PtpDataResult
import com.nikonst.app.protocol.PtpInitFailException
import com.nikonst.app.protocol.PtpIpConnection
import com.nikonst.app.protocol.PtpLinkException
import com.nikonst.app.protocol.PtpRc
import com.nikonst.app.protocol.PtpSessionOpenException
import com.nikonst.app.protocol.PtpSinkException
import com.nikonst.app.protocol.PtpTimeoutException
import com.nikonst.app.protocol.ViewerImageData
import com.nikonst.app.protocol.extractJpeg
import com.nikonst.app.protocol.isJpeg
import com.nikonst.app.transfer.TransferCamera
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
import javax.net.SocketFactory

/**
 * Owns the single camera session: PTP/IP handshake -> host pairing -> media listing, plus reconnect and
 * the TransferCamera operations. All PTP traffic is serialized by the transport's command lock.
 *
 * Reconnect invariant: a freshly opened transport is only published as [activeTransport] once the session is
 * ready ([finishConnected]). Drops during reconnection are therefore handled by the reconnect retry loop itself,
 * never by [handleLinkLost] (which would otherwise cancel the running reconnect job).
 */
class CameraSessionManager(
    private val scope: CoroutineScope,
    private val prefs: AppPreferences,
    private val log: (String) -> Unit = {},
    private val socketFactoryFor: (host: String, localAddress: String?) -> SocketFactory? = { _, _ -> null },
) : TransferCamera {
    companion object {
        private const val HOST_REG_SETTLE_MS = 8_500L
        private const val PAIR_EVENT_TIMEOUT_MS = 8_000L
        private const val PAIR_RECONNECT_BUDGET_MS = 30_000L
        private const val AUTO_RECONNECT_BUDGET_MS = 20_000L
        private const val TRANSFER_RECONNECT_BUDGET_MS = 25_000L
        private const val MAX_VIEWER_BYTES = 48L * 1024 * 1024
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
        log("connect start ${endpoint.host}:${endpoint.port} local=${endpoint.localAddress ?: "-"} manualPairing=$manualPairing")
        // Camera Wi-Fi AP / smart-device mode serves the standard PTP object model without host pairing, so try
        // GetDeviceInfo + media listing first. Only when listing is rejected (or returns an empty, unknown-mode list)
        // reopen a fresh session and send 0x952B as the very first operation, as required by Nikon's pairing handshake.
        var pairFirst = manualPairing
        var allowEmptyAfterProbe = false
        var pairingProbeAttempted = false

        try {
            while (true) {
                val transport = openTransport(endpoint)
                if (manualDisconnect) {
                    runCatching { transport.close(false) }
                    return
                }
                val client = NikonCameraClient(transport, log)
                val cameraKey = AppPreferences.bytesToHex(transport.cameraGuid)
                activeTransport = transport
                activeClient = client
                currentCameraKey = cameraKey
                currentEndpoint = endpoint

                var probedThisSession = false
                if (pairFirst) {
                    probedThisSession = true
                    pairingProbeAttempted = true
                    log("probing host pairing (0x952B) on fresh session")
                    val probe = withContext(Dispatchers.IO) { client.probePairing() }
                    if (manualDisconnect) {
                        closeActiveTransport(graceful = false)
                        return
                    }
                    if (probe.available && probe.prompt != null) {
                        pairingLatch = CompletableDeferred()
                        pairingPrompt = probe.prompt
                        activeTransport = transport
                        activeClient = client
                        _state.value = CameraState.PairingRequired(transport.cameraName, probe.prompt)
                        return
                    }
                    log("pairing probe not available (code=0x%04X), continuing with normal listing".format(probe.code))
                }

                _state.value = CameraState.Connecting("正在读取相机存储卡…")
                val infoAndListing = try {
                    val info = withContext(Dispatchers.IO) { client.loadDeviceInfo() }
                    if (manualDisconnect) {
                        closeActiveTransport(graceful = false)
                        return
                    }
                    val listing = withContext(Dispatchers.IO) { client.listMedia() }
                    info to listing
                } catch (e: CameraAccessException) {
                    closeActiveTransport(graceful = false)
                    if (manualDisconnect) return
                    log("media access rejected (0x%04X): %s".format(e.code, e.message))
                    if (!probedThisSession) {
                        // Reopen a fresh session so 0x952B is sent immediately after OpenSession.
                        pairFirst = true
                        allowEmptyAfterProbe = false
                        _state.value = CameraState.Connecting("需要主机配对，正在重新建立会话…")
                        continue
                    }
                    throw e
                }
                if (manualDisconnect) {
                    closeActiveTransport(graceful = false)
                    return
                }
                val (info, listing) = infoAndListing
                val emptyUnknown = listing.mode == AccessMode.UNKNOWN && listing.items.isEmpty()
                if (emptyUnknown && !probedThisSession && !allowEmptyAfterProbe) {
                    log("empty listing on unknown mode -> reopen fresh session to probe pairing")
                    closeActiveTransport(graceful = false)
                    if (manualDisconnect) return
                    pairFirst = true
                    allowEmptyAfterProbe = true
                    _state.value = CameraState.Connecting("正在确认相机状态…")
                    continue
                }
                log("connect ok camera=$cameraKey mode=${listing.mode} items=${listing.items.size} pairingProbe=$pairingProbeAttempted")
                finishConnected(transport, client, endpoint, info, listing, cameraKey, listing.mode)
                return
            }
        } catch (e: CancellationException) {
            closeActiveTransport(graceful = false)
            throw e
        } catch (e: Exception) {
            closeActiveTransport(graceful = false)
            log("connect failed: ${e.javaClass.simpleName}: ${e.message}")
            if (!manualDisconnect) _state.value = failureFor(e)
        }
    }

    private fun failureFor(e: Exception): CameraState.Failed = when (e) {
        is PtpInitFailException -> if (e.reason == 1) {
            CameraState.Failed(
                message = "这台相机已绑定其他设备，拒绝了本机连接",
                hint = "请确认手机连接的是相机自身 Wi-Fi（相机屏幕显示的 SSID）。若相机处于「连接到计算机 / 连接到 PC」STA 模式，请在相机上删除旧配置并重建后再试。",
                retryable = true,
                needsReset = true,
            )
        } else {
            CameraState.Failed("相机拒绝连接（${e.message}）", hint = "请确认相机处于 Wi-Fi 等待连接画面（如 连接至智能设备 → Wi-Fi 连接）后重试。", retryable = true)
        }
        is CameraAccessException -> CameraState.Failed(
            message = e.message ?: "相机拒绝了媒体访问",
            hint = "请确认手机连接的是相机 Wi-Fi 且相机处于 Wi-Fi 等待连接画面；如果相机要求主机配对，请点击「重新配对」。",
            retryable = true,
        )
        is PtpTimeoutException -> CameraState.Failed(
            message = "连接相机超时（${e.message}）",
            hint = "请确认手机仍连接相机 Wi-Fi（勿自动切回移动数据），且相机停留在 Wi-Fi 连接等待画面。",
            retryable = true,
        )
        is PtpLinkException -> {
            val detail = e.message.orEmpty()
            val dropped = listOf("abort", "closed", "reset", "中断", "关闭").any { detail.contains(it, ignoreCase = true) }
            CameraState.Failed(
                message = if (detail.startsWith("无法连接相机")) detail else "无法连接相机：$detail",
                hint = if (dropped) {
                    "相机可能已退出 Wi-Fi 模式：请在相机上重新进入 连接至智能设备 → Wi-Fi 连接 → 建立 Wi-Fi 连接，保持显示 SSID 的画面后再点重试。"
                } else {
                    "请确认手机已连接相机 Wi-Fi，且相机 IP 可达（常见 192.168.1.1:15740）后重试。"
                },
                retryable = true,
            )
        }
        else -> CameraState.Failed(
            message = "连接失败：${e.message ?: e.javaClass.simpleName}",
            hint = "请检查手机与相机 Wi-Fi 的连接状态后重试。",
            retryable = true,
        )
    }

    private suspend fun openTransport(
        endpoint: CameraEndpoint,
        connectTimeoutMs: Int = 5_000,
        handshakeTimeoutMs: Int = 12_000,
    ): PtpIpConnection = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        for (attempt in 0 until 2) {
            val local = endpoint.localAddress?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
            val wifiSocketFactory = runCatching { socketFactoryFor(endpoint.host, endpoint.localAddress) }.getOrNull()
            lateinit var created: PtpIpConnection
            created = PtpIpConnection(
                host = endpoint.host,
                port = endpoint.port,
                localAddress = local,
                guid = prefs.hostGuid(),
                hostName = prefs.hostName,
                // Real Nikon bodies can reset the connection when the event socket is opened immediately after
                // InitCommandAck. A 650 ms settle delay matches the behavior observed with reference clients.
                eventSettleMs = 650L,
                connectTimeoutMs = connectTimeoutMs,
                handshakeTimeoutMs = handshakeTimeoutMs,
                socketFactory = wifiSocketFactory,
                log = { msg -> log("ptp: $msg") },
                onEvent = { event -> if (event.code == 0x4008) pairingLatch?.complete(Unit) },
                onLinkLost = { error -> handleLinkLost(created, error) },
            )
            try {
                created.open()
                return@withContext created
            } catch (e: PtpInitFailException) {
                runCatching { created.close(false) }
                throw e
            } catch (e: PtpSessionOpenException) {
                runCatching { created.close(false) }
                lastError = e
                if (e.code != PtpRc.SESSION_ALREADY_OPEN) throw e
                // Stale session on the camera: retry once with another random session id (created by open()).
            } catch (e: PtpSinkException) {
                runCatching { created.close(false) }
                throw e
            } catch (e: Throwable) {
                runCatching { created.close(false) }
                lastError = e
                if (attempt == 0) {
                    log("handshake attempt 1 failed: ${e.javaClass.simpleName}: ${e.message}; retrying once")
                    delay(350)
                } else {
                    throw e
                }
            }
        }
        throw lastError ?: PtpLinkException("无法打开相机会话")
    }

    private fun finishConnected(
        transport: PtpIpConnection,
        client: NikonCameraClient,
        endpoint: CameraEndpoint,
        info: CameraDeviceInfo?,
        listing: MediaListing,
        cameraKey: String,
        mode: AccessMode,
    ) {
        activeTransport = transport
        activeClient = client
        currentCameraKey = cameraKey
        pairingPrompt = null
        pairingLatch = null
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
        fun aborted(): Boolean = pairingPrompt !== prompt || manualDisconnect

        try {
            if (prompt is PairingPrompt.EnterCode) {
                _state.value = CameraState.PairingConfirming("正在向相机确认配对…")
            } else {
                _state.value = CameraState.PairingConfirming("相机正在应用主机配置（约 9 秒），请保持相机开机…")
                delay(HOST_REG_SETTLE_MS)
                if (aborted()) return@withLock false
                _state.value = CameraState.PairingConfirming("正在向相机确认配对…")
            }
            var code = withContext(Dispatchers.IO) { client.confirmPairing() }
            if (prompt is PairingPrompt.CameraConfirm) {
                var retries = 0
                while (code != PtpRc.OK && retries < 2) {
                    delay(1_500)
                    if (aborted()) return@withLock false
                    retries++
                    code = withContext(Dispatchers.IO) { client.confirmPairing() }
                }
            }
            if (aborted()) return@withLock false
            if (code != PtpRc.OK) {
                closeActiveTransport(graceful = false)
                pairingPrompt = null
                pairingLatch = null
                _state.value = CameraState.Failed(
                    message = "相机未接受配对确认（${PtpRc.describe(code)}）",
                    hint = "请让相机停留在 Wi-Fi 连接 / 主机配置向导画面（不同模式名称不同），然后重新搜索连接。",
                    retryable = true,
                )
                return@withLock false
            }
            if (prompt is PairingPrompt.EnterCode) {
                _state.value = CameraState.PairingConfirming("请在相机屏幕上按 OK 确认本机，确认后会自动继续…")
                val latch = pairingLatch
                withTimeoutOrNull(PAIR_EVENT_TIMEOUT_MS) { latch?.await() }
                if (aborted()) return@withLock false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (aborted()) return@withLock false
            closeActiveTransport(graceful = false)
            pairingPrompt = null
            pairingLatch = null
            _state.value = CameraState.Failed(
                message = "配对确认失败：${e.message ?: "连接中断"}",
                hint = "请确认手机仍连接相机 Wi-Fi，然后重新连接。",
                retryable = true,
            )
            return@withLock false
        }

        // 0x935A succeeded: the camera has already stored this GUID, so remember it locally even if the
        // network needs a few seconds to come back.
        prefs.markCameraPaired(cameraKey)
        pairingPrompt = null
        pairingLatch = null
        _state.value = CameraState.PairingConfirming("配对已确认，正在重新连接相机…")
        closeActiveTransport(graceful = false)
        if (manualDisconnect) return@withLock false
        _state.value = CameraState.Reconnecting("配对成功，等待相机网络恢复…")
        val ok = reconnectInternalLocked(
            endpoint = endpoint,
            cameraKey = cameraKey,
            previousListing = null,
            previousMode = AccessMode.UNKNOWN,
            attempts = 12,
            delays = listOf(1_200L, 1_500L, 1_500L, 1_500L, 2_000L, 2_000L, 2_000L, 2_000L, 2_000L, 2_500L, 2_500L),
            loadFullListing = true,
            totalBudgetMs = PAIR_RECONNECT_BUDGET_MS,
        )
        if (!ok && !manualDisconnect) {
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
        pairingLatch?.complete(Unit)
        pairingLatch = null
        manualDisconnect = true
        val t = activeTransport
        activeTransport = null
        activeClient = null
        _state.value = CameraState.Idle
        if (t != null) {
            scope.launch(Dispatchers.IO) { runCatching { t.close(false) } }
        }
    }

    // ---------------------------------------------------------------- reconnect / link loss

    private fun handleLinkLost(lost: PtpIpConnection, error: Throwable) {
        if (manualDisconnect || activeTransport !== lost) return
        // Never cancel a running reconnect here: drops during reconnection are handled inside the reconnect loop.
        // A new job simply waits for connectMutex and re-checks whether the transport it was created for is still current.
        autoReconnectJob = scope.launch {
            connectMutex.withLock {
                if (manualDisconnect || activeTransport !== lost) return@withLock
                if (pairingPrompt != null) {
                    closeActiveTransport(graceful = false)
                    pairingPrompt = null
                    pairingLatch = null
                    _state.value = CameraState.Failed(
                        message = "配对过程中连接中断", hint = "请确认手机仍连接相机 Wi-Fi，然后重新连接。", retryable = true,
                    )
                    return@withLock
                }
                val endpoint = currentEndpoint ?: return@withLock
                val previous = _state.value as? CameraState.Connected
                log("link lost (${error.message}); auto reconnect to ${endpoint.host}:${endpoint.port}")
                _state.value = CameraState.Reconnecting("连接中断，正在自动重连相机…")
                val ok = reconnectInternalLocked(
                    endpoint = endpoint,
                    cameraKey = currentCameraKey,
                    previousListing = previous?.listing,
                    previousMode = previous?.mode ?: AccessMode.UNKNOWN,
                    attempts = 4,
                    delays = listOf(600L, 1_200L, 2_000L, 3_000L),
                    loadFullListing = previous?.listing == null,
                    totalBudgetMs = AUTO_RECONNECT_BUDGET_MS,
                )
                if (!ok && !manualDisconnect) {
                    _state.value = CameraState.Failed(
                        message = "与相机的连接已断开（${error.message ?: "链路中断"}）",
                        hint = "请确认手机仍连接相机 Wi-Fi，然后点击重试。",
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
        totalBudgetMs: Long,
    ): Boolean {
        var lastError: Throwable? = null
        val deadline = System.currentTimeMillis() + totalBudgetMs
        for (i in 0 until attempts) {
            if (manualDisconnect) return false
            val now = System.currentTimeMillis()
            if (now >= deadline) break
            var transport: PtpIpConnection? = null
            try {
                val remaining = (deadline - now).coerceAtLeast(500L)
                transport = openTransport(
                    endpoint = endpoint,
                    connectTimeoutMs = minOf(2_500, remaining.toInt()),
                    handshakeTimeoutMs = minOf(8_000, remaining.toInt()),
                )
                if (manualDisconnect) {
                    runCatching { transport.close(false) }
                    return false
                }
                val client = NikonCameraClient(transport, log)
                val info = withContext(Dispatchers.IO) { client.loadDeviceInfo() }
                if (manualDisconnect) {
                    runCatching { transport.close(false) }
                    return false
                }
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
                if (manualDisconnect) {
                    runCatching { transport.close(false) }
                    return false
                }
                finishConnected(transport, client, endpoint, info, listing, cameraKey, mode)
                return true
            } catch (e: CancellationException) {
                runCatching { transport?.close(false) }
                throw e
            } catch (e: Exception) {
                lastError = e
                runCatching { transport?.close(false) }
                if (manualDisconnect) return false
                if (i < attempts - 1) {
                    val wanted = delays.getOrElse(i) { delays.lastOrNull() ?: 1_500L }
                    val wait = wanted.coerceAtMost((deadline - System.currentTimeMillis()).coerceAtLeast(0L))
                    if (wait <= 0L) break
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
                totalBudgetMs = TRANSFER_RECONNECT_BUDGET_MS,
            )
            if (!ok && !manualDisconnect) {
                _state.value = CameraState.Failed(
                    message = "无法重新连接相机",
                    hint = "已下载的部分会保留。请确认手机仍连接相机 Wi-Fi，然后点击重试。",
                    retryable = true,
                )
            }
            ok
        }
    }

    /** Non-blocking: marks the session as manually closed immediately and closes sockets on an IO thread. */
    fun disconnect() {
        manualDisconnect = true
        autoReconnectJob?.cancel()
        pairingPrompt = null
        pairingLatch?.complete(Unit)
        pairingLatch = null
        val t = activeTransport
        activeTransport = null
        activeClient = null
        _state.value = CameraState.Idle
        if (t != null) {
            scope.launch(Dispatchers.IO) { runCatching { t.close(true) } }
        }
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

    // ---------------------------------------------------------------- viewer / EXIF (on-demand)

    /** EXIF orientation (1..8) of the camera original; fetched from a small header prefix. */
    suspend fun fetchOrientation(media: CameraMedia): Int? = withContext(Dispatchers.IO) {
        val client = activeClient ?: return@withContext null
        try {
            client.getOrientation(media)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Loads a sharp in-app preview: the full original JPEG (chunked like downloads) for photos, the largest embedded
     * JPEG for RAW files, plus EXIF for orientation and the info sheet. Falls back to the camera's large thumbnail.
     */
    suspend fun fetchViewerImage(media: CameraMedia, onProgress: (Float) -> Unit = {}): ViewerImageData? = withContext(Dispatchers.IO) {
        val client = activeClient ?: return@withContext null
        try {
            when (media.kind) {
                MediaKind.PHOTO -> fetchFullPhoto(client, media, onProgress)?.let { bytes ->
                    ViewerImageData(bytes, ExifReader.read(bytes), fullResolution = true)
                } ?: previewFallback(client, media)
                MediaKind.RAW -> rawEmbeddedPreview(client, media, onProgress) ?: previewFallback(client, media)
                else -> previewFallback(client, media)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun previewFallback(client: NikonCameraClient, media: CameraMedia): ViewerImageData? {
        val bytes = client.getPreview(media) ?: return null
        val exif = runCatching {
            val head = client.readPrefix(media, 64 * 1024)
            if (head != null) ExifReader.read(head) else ExifReader.read(bytes)
        }.getOrElse { ExifReader.read(bytes) }
        return ViewerImageData(bytes, exif, fullResolution = false)
    }

    private suspend fun fetchFullPhoto(client: NikonCameraClient, media: CameraMedia, onProgress: (Float) -> Unit): ByteArray? {
        val size = media.size
        if (size <= 0 || size > MAX_VIEWER_BYTES) return null
        val total = size.toInt()
        val out = ByteArray(total)
        var written = 0
        var lastProgress = 0f
        var useEx = client.mode == AccessMode.DIRECT

        suspend fun readChunk(length: Int): Boolean {
            val start = written
            val offset = written.toLong()
            val result = try {
                client.readRangeInto(media, offset, length, 30_000) { b, o, l ->
                    val n = minOf(l, total - written)
                    if (n > 0) {
                        System.arraycopy(b, o, out, written, n)
                        written += n
                    }
                    val p = written.toFloat() / total
                    if (p - lastProgress >= 0.01f || written == total) {
                        lastProgress = p
                        onProgress(p)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (result != null && result.isOk && written > start) return true
            written = start
            onProgress(start.toFloat() / total)
            return false
        }

        while (written < total) {
            currentCoroutineContext().ensureActive()
            val length = minOf(8 * 1024 * 1024, total - written)
            if (!readChunk(length)) {
                if (!useEx && client.mode == AccessMode.STANDARD) {
                    useEx = true
                    if (!readChunk(length)) return null
                } else {
                    return null
                }
            }
        }
        return if (written == total) out else null
    }

    private suspend fun rawEmbeddedPreview(client: NikonCameraClient, media: CameraMedia, onProgress: (Float) -> Unit): ViewerImageData? {
        val size = media.size.takeIf { it > 0 } ?: Long.MAX_VALUE
        val headLen = minOf(DirectPreviewParser.HEAD_BYTES.toLong(), size).toInt()
        val head = client.readRange(media, 0, headLen) ?: return null
        onProgress(0.1f)
        val rawExif = ExifReader.read(head)
        val ranges = DirectPreviewParser.findEmbeddedJpegs(head)
        val pick = DirectPreviewParser.pickLargestJpeg(ranges, if (media.size > 0) media.size else Long.MAX_VALUE)
        if (pick != null) {
            val len = pick.last - pick.first + 1
            if (len in 1..DirectPreviewParser.MAX_EMBEDDED_BYTES.toLong()) {
                val raw = if (pick.last < head.size) {
                    head.copyOfRange(pick.first.toInt(), (pick.last + 1).toInt())
                } else {
                    client.readRange(media, pick.first, len.toInt(), 20_000)
                }
                val jpeg = raw?.let { extractJpeg(it) ?: it.takeIf { b -> isJpeg(b) } }
                if (jpeg != null) {
                    val jpegHasExif = ExifReader.hasExif(jpeg)
                    val jpegExif = if (jpegHasExif) ExifReader.read(jpeg) else PhotoExif()
                    onProgress(1f)
                    return ViewerImageData(jpeg, mergeExif(jpegExif.takeIf { jpegHasExif }, rawExif), fullResolution = false)
                }
            }
        }
        return null
    }

    private fun mergeExif(primary: PhotoExif?, fallback: PhotoExif?): PhotoExif {
        if (primary == null) return fallback ?: PhotoExif()
        if (fallback == null) return primary
        return PhotoExif(
            orientation = primary.orientation,
            make = primary.make ?: fallback.make,
            model = primary.model ?: fallback.model,
            lens = primary.lens ?: fallback.lens,
            dateTimeOriginal = primary.dateTimeOriginal ?: fallback.dateTimeOriginal,
            exposureTimeSeconds = primary.exposureTimeSeconds ?: fallback.exposureTimeSeconds,
            fNumber = primary.fNumber ?: fallback.fNumber,
            iso = primary.iso ?: fallback.iso,
            focalLengthMm = primary.focalLengthMm ?: fallback.focalLengthMm,
            pixelWidth = primary.pixelWidth ?: fallback.pixelWidth,
            pixelHeight = primary.pixelHeight ?: fallback.pixelHeight,
        )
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
