package com.seagazer.nikz.connection

import com.seagazer.nikz.data.AppPreferences
import com.seagazer.nikz.protocol.AccessMode
import com.seagazer.nikz.protocol.CameraAccessException
import com.seagazer.nikz.protocol.CameraDeviceInfo
import com.seagazer.nikz.protocol.CameraMedia
import com.seagazer.nikz.protocol.DirectPreviewParser
import com.seagazer.nikz.protocol.ExifReader
import com.seagazer.nikz.protocol.LiveFrameResult
import com.seagazer.nikz.protocol.LiveViewFrame
import com.seagazer.nikz.protocol.MediaKind
import com.seagazer.nikz.protocol.MediaListing
import com.seagazer.nikz.protocol.NikonCameraClient
import com.seagazer.nikz.protocol.PairingPrompt
import com.seagazer.nikz.protocol.PhotoExif
import com.seagazer.nikz.protocol.PtpDataResult
import com.seagazer.nikz.protocol.PtpInitFailException
import com.seagazer.nikz.protocol.PtpIpConnection
import com.seagazer.nikz.protocol.PtpLinkException
import com.seagazer.nikz.protocol.PtpRc
import com.seagazer.nikz.protocol.PtpSessionOpenException
import com.seagazer.nikz.protocol.PtpSinkException
import com.seagazer.nikz.protocol.PtpTimeoutException
import com.seagazer.nikz.protocol.PtpTransport
import com.seagazer.nikz.protocol.PtpUsbConnection
import com.seagazer.nikz.protocol.PtpUsbPipe
import com.seagazer.nikz.protocol.RemoteControlClient
import com.seagazer.nikz.protocol.RemoteOpResult
import com.seagazer.nikz.protocol.RemotePropertyState
import com.seagazer.nikz.protocol.UsbCameraIdentity
import com.seagazer.nikz.protocol.ViewerImageData
import com.seagazer.nikz.protocol.extractJpeg
import com.seagazer.nikz.protocol.isJpeg
import com.seagazer.nikz.protocol.jpegDimensions
import com.seagazer.nikz.transfer.TransferCamera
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
    /** Opens the USB PTP interface for a [CameraLink.USB] endpoint; null when USB Host is unavailable. */
    private val usbPipeFactory: ((CameraEndpoint) -> PtpUsbPipe)? = null,
) : TransferCamera {
    companion object {
        private const val HOST_REG_SETTLE_MS = 8_500L
        private const val PAIR_EVENT_TIMEOUT_MS = 8_000L
        private const val PAIR_RECONNECT_BUDGET_MS = 30_000L
        private const val AUTO_RECONNECT_BUDGET_MS = 20_000L
        private const val TRANSFER_RECONNECT_BUDGET_MS = 25_000L
        private const val MAX_VIEWER_BYTES = 48L * 1024 * 1024
        private const val VIEWER_CHUNK_BYTES = 1024 * 1024
        private const val FAST_JPEG_HEAD_BYTES = 256 * 1024
        private const val MAX_FAST_PREVIEW_BYTES = 3L * 1024 * 1024
    }

    private val _state = MutableStateFlow<CameraState>(CameraState.Idle)
    val state: StateFlow<CameraState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val connectMutex = Mutex()

    @Volatile private var activeTransport: PtpTransport? = null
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
        // Closing a previous transport may wait for an in-flight USB bulk transfer or socket I/O: never on Main.
        withContext(Dispatchers.IO) {
            connectMutex.withLock { connectLocked(endpoint, manualPairing) }
        }
    }

    private suspend fun connectLocked(endpoint: CameraEndpoint, manualPairing: Boolean) {
        autoReconnectJob?.cancel()
        manualDisconnect = false
        closeActiveTransport(graceful = true)
        pairingPrompt = null
        pairingLatch = null
        // Remember the endpoint before opening so a failed attempt can be retried from the error card (USB
        // device ids are transient and have no persisted "last endpoint" entry).
        currentEndpoint = endpoint
        _state.value = CameraState.Connecting(if (endpoint.isUsb) "正在连接 USB 相机…" else "正在连接相机…")
        log("connect start ${endpoint.logLabel} local=${endpoint.localAddress ?: "-"} manualPairing=$manualPairing link=${endpoint.link}")
        // Camera Wi-Fi AP / smart-device mode serves the standard PTP object model without host pairing, so try
        // GetDeviceInfo + media listing first. Only when listing is rejected (or returns an empty, unknown-mode list)
        // reopen a fresh session and send 0x952B as the very first operation, as required by Nikon's pairing handshake.
        // PTP/USB has no host pairing handshake at all.
        var pairFirst = manualPairing && !endpoint.isUsb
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
                    if (!probedThisSession && !endpoint.isUsb) {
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
                if (emptyUnknown && !endpoint.isUsb && !probedThisSession && !allowEmptyAfterProbe) {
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
            if (!manualDisconnect) _state.value = failureFor(e, endpoint)
        }
    }

    private fun failureFor(e: Exception, endpoint: CameraEndpoint): CameraState.Failed {
        val usb = endpoint.isUsb
        return when (e) {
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
            hint = if (usb) {
                "请确认相机保持开机、存储卡已插入，且相机 USB 模式为 MTP/PTP 后重试。"
            } else {
                "请确认手机连接的是相机 Wi-Fi 且相机处于 Wi-Fi 等待连接画面；如果相机要求主机配对，请点击「重新配对」。"
            },
            retryable = true,
        )
        is PtpTimeoutException -> CameraState.Failed(
            message = "连接相机超时（${e.message}）",
            hint = if (usb) {
                "请确认 USB 数据线仍连接、相机保持开机后重试；如仍失败请重新插拔数据线。"
            } else {
                "请确认手机仍连接相机 Wi-Fi（勿自动切回移动数据），且相机停留在 Wi-Fi 连接等待画面。"
            },
            retryable = true,
        )
        is PtpLinkException -> {
            val detail = e.message.orEmpty()
            val dropped = listOf("abort", "closed", "reset", "中断", "关闭", "断开").any { detail.contains(it, ignoreCase = true) }
            CameraState.Failed(
                message = if (detail.startsWith("无法连接相机")) detail else (if (usb) detail.ifBlank { "无法连接 USB 相机" } else "无法连接相机：$detail"),
                hint = if (usb) {
                    when {
                        detail.contains("授权") -> "请在系统弹窗中允许 Z 访问 USB 设备；若未弹出，请重新插拔数据线后再点「USB 连接相机」。"
                        dropped -> "USB 相机可能已断开或休眠：请确认数据线已插紧、相机保持开机，然后点击重试（必要时重新插拔数据线后在弹窗中允许访问）。"
                        else -> "请确认使用支持数据传输的 USB-C 数据线直连相机与手机，相机保持开机；若相机菜单有「USB / USB 数据连接」选项请选择「MTP/PTP」后重试。"
                    }
                } else if (dropped) {
                    "相机可能已退出 Wi-Fi 模式：请在相机上重新进入 连接至智能设备 → Wi-Fi 连接 → 建立 Wi-Fi 连接，保持显示 SSID 的画面后再点重试。"
                } else {
                    "请确认手机已连接相机 Wi-Fi，且相机处于 Wi-Fi 连接等待画面后重试。"
                },
                retryable = true,
            )
        }
        else -> CameraState.Failed(
            message = "连接失败：${e.message ?: e.javaClass.simpleName}",
            hint = if (usb) "请检查 USB 连接与授权状态后重试。" else "请检查手机与相机 Wi-Fi 的连接状态后重试。",
            retryable = true,
        )
        }
    }

    private suspend fun openTransport(
        endpoint: CameraEndpoint,
        connectTimeoutMs: Int = 5_000,
        handshakeTimeoutMs: Int = 12_000,
    ): PtpTransport = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        for (attempt in 0 until 2) {
            var created: PtpTransport? = null
            try {
                created = createTransport(endpoint, connectTimeoutMs, handshakeTimeoutMs)
                created.open()
                return@withContext created
            } catch (e: PtpInitFailException) {
                runCatching { created?.close(false) }
                throw e
            } catch (e: PtpSessionOpenException) {
                runCatching { created?.close(false) }
                lastError = e
                if (e.code != PtpRc.SESSION_ALREADY_OPEN) throw e
                // Stale session on the camera: retry once with another random session id (created by open()).
            } catch (e: PtpSinkException) {
                runCatching { created?.close(false) }
                throw e
            } catch (e: Throwable) {
                runCatching { created?.close(false) }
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

    private fun createTransport(
        endpoint: CameraEndpoint,
        connectTimeoutMs: Int,
        handshakeTimeoutMs: Int,
    ): PtpTransport {
        if (endpoint.isUsb) {
            val factory = usbPipeFactory ?: throw PtpLinkException("此设备不支持 USB 相机连接")
            val pipe = factory(endpoint)
            val guid = UsbCameraIdentity.guid(
                endpoint.usbVendorId,
                endpoint.usbProductId,
                endpoint.usbSerial ?: endpoint.displayName ?: endpoint.usbDeviceName,
            )
            lateinit var usb: PtpUsbConnection
            usb = PtpUsbConnection(
                pipe = pipe,
                guid = guid,
                cameraName = endpoint.displayName ?: "Nikon 相机",
                host = endpoint.usbDeviceName ?: "usb",
                log = { msg -> log("usb: $msg") },
                onLinkLost = { error -> handleLinkLost(usb, error) },
            )
            return usb
        }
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
        return created
    }

    private fun finishConnected(
        transport: PtpTransport,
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
        if (!endpoint.isUsb && mode != AccessMode.UNKNOWN) prefs.markCameraPaired(cameraKey)
        val name = info?.displayModel?.takeIf { it.isNotBlank() } ?: transport.cameraName
        val resolved = endpoint.copy(displayName = name)
        currentEndpoint = resolved
        // USB endpoints carry a transient deviceId and are rediscovered from UsbManager; only IP is "last endpoint".
        if (!resolved.isUsb) prefs.saveLastEndpoint(resolved, name)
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

    private fun handleLinkLost(lost: PtpTransport, error: Throwable) {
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
                if (endpoint.isUsb && error.message.orEmpty().contains("已断开")) {
                    // Explicit unplug broadcast: retrying a device that is gone only delays the error card.
                    closeActiveTransport(graceful = false)
                    _state.value = CameraState.Failed(
                        message = "USB 相机已断开",
                        hint = "请重新连接 USB 数据线并打开相机，然后点击「USB 连接相机」重新连接。",
                        retryable = true,
                    )
                    return@withLock
                }
                log("link lost (${error.message}); auto reconnect to ${endpoint.logLabel}")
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
                        hint = if (endpoint.isUsb) "请确认 USB 数据线仍连接且相机保持开机，然后点击重试。" else "请确认手机仍连接相机 Wi-Fi，然后点击重试。",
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
            var transport: PtpTransport? = null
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
                    hint = if (currentEndpoint?.isUsb == true) {
                        "已下载的部分会保留。请确认 USB 数据线仍连接且相机保持开机，然后点击重试。"
                    } else {
                        "已下载的部分会保留。请确认手机仍连接相机 Wi-Fi，然后点击重试。"
                    },
                    retryable = true,
                )
            }
            ok
        }
    }

    /** Called by the USB monitor when a camera is unplugged, so an idle connected session notices promptly. */
    fun onUsbDeviceDetached(deviceId: Int) {
        val endpoint = currentEndpoint ?: return
        if (!endpoint.isUsb || endpoint.usbDeviceId != deviceId) return
        val transport = activeTransport as? PtpUsbConnection ?: return
        transport.notifyExternalLinkLost("USB 相机已断开")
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
     * Loads a fast, sharp preview for the viewer without downloading the whole original:
     * JPEG -> the largest MPF embedded preview (e.g. Z6II 1620×1080, ~0.7 MB); RAW -> the mid-size embedded
     * JPEG (~1620 px) found via the larger preview head. Returns null when the object has no such embedded
     * preview (the caller then falls back to [fetchViewerFull]). [shouldContinue] is polled between network
     * requests so a superseded page can stop early.
     */
    suspend fun fetchViewerPreview(media: CameraMedia, shouldContinue: () -> Boolean = { true }): ViewerImageData? = withContext(Dispatchers.IO) {
        val client = activeClient ?: return@withContext null
        try {
            val data = when (media.kind) {
                MediaKind.PHOTO -> jpegFastPreview(client, media, shouldContinue)
                MediaKind.RAW -> rawEmbeddedPreview(client, media, onProgress = {}, fastOnly = true)
                else -> null
            }
            if (shouldContinue()) data else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Loads the full-fidelity viewer image: the complete original JPEG for photos (chunked, with progress),
     * the largest embedded JPEG (full-size preview) for RAW, else the camera's large thumbnail.
     * [chunkBytes] keeps viewer fetches small enough to abort promptly when the user swipes away;
     * [shouldContinue] is checked before each chunk.
     */
    suspend fun fetchViewerFull(
        media: CameraMedia,
        onProgress: (Float) -> Unit = {},
        shouldContinue: () -> Boolean = { true },
        chunkBytes: Int = VIEWER_CHUNK_BYTES,
    ): ViewerImageData? = withContext(Dispatchers.IO) {
        val client = activeClient ?: return@withContext null
        if (!shouldContinue()) return@withContext null
        try {
            when (media.kind) {
                MediaKind.PHOTO -> {
                    val bytes = fetchFullPhoto(client, media, onProgress, chunkBytes, shouldContinue)
                    when {
                        bytes != null -> ViewerImageData(bytes, ExifReader.read(bytes), fullResolution = true)
                        // Superseded by a swipe: stop without extra fallback requests.
                        !shouldContinue() -> null
                        else -> previewFallback(client, media)
                    }
                }
                MediaKind.RAW -> {
                    val data = rawEmbeddedPreview(client, media, onProgress, fastOnly = false)
                    when {
                        data != null -> data
                        !shouldContinue() -> null
                        else -> previewFallback(client, media)
                    }
                }
                else -> previewFallback(client, media)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Fast JPEG preview: reads the header prefix, parses the MPF APP2 table (Nikon JPEGs embed a ~1620 px
     * secondary JPEG near the end of the file) and range-reads only that embedded JPEG. A small file covered
     * entirely by the prefix is returned as the full original.
     */
    private fun jpegFastPreview(client: NikonCameraClient, media: CameraMedia, shouldContinue: () -> Boolean): ViewerImageData? {
        val size = media.size
        val headLen = if (size > 0) minOf(FAST_JPEG_HEAD_BYTES.toLong(), size).toInt() else FAST_JPEG_HEAD_BYTES
        if (headLen < 16) return null
        val head = client.readPreviewHead(media, headLen) ?: return null
        if (!shouldContinue()) return null
        val ranges = DirectPreviewParser.findEmbeddedJpegs(head)
        val pick = DirectPreviewParser.pickLargestJpeg(ranges, if (size > 0) size else Long.MAX_VALUE) ?: return null
        val len = pick.last - pick.first + 1
        val wholeFile = pick.first == 0L && (size <= 0 || len >= size)
        if (!wholeFile && len > MAX_FAST_PREVIEW_BYTES) return null
        val bytes = if (pick.last < head.size) {
            head.copyOfRange(pick.first.toInt(), (pick.last + 1).toInt())
        } else {
            client.readRange(media, pick.first, len.toInt(), 15_000) ?: return null
        }
        val jpeg = extractJpeg(bytes) ?: bytes.takeIf { isJpeg(it) } ?: return null
        val mainExif = ExifReader.read(head)
        val embeddedExif = runCatching { ExifReader.read(jpeg) }.getOrNull()
        val exif = if (mainExif != PhotoExif()) mainExif.withFallback(embeddedExif) else embeddedExif ?: PhotoExif()
        return ViewerImageData(jpeg, exif, fullResolution = wholeFile)
    }

    private fun previewFallback(client: NikonCameraClient, media: CameraMedia): ViewerImageData? {
        val bytes = client.getPreview(media) ?: return null
        val exif = runCatching {
            val head = client.readPrefix(media, 64 * 1024)
            if (head != null) ExifReader.read(head) else ExifReader.read(bytes)
        }.getOrElse { ExifReader.read(bytes) }
        return ViewerImageData(bytes, exif, fullResolution = false)
    }

    private suspend fun fetchFullPhoto(
        client: NikonCameraClient,
        media: CameraMedia,
        onProgress: (Float) -> Unit,
        chunkBytes: Int,
        shouldContinue: () -> Boolean,
    ): ByteArray? {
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

        val step = chunkBytes.coerceIn(64 * 1024, 8 * 1024 * 1024)
        while (written < total) {
            currentCoroutineContext().ensureActive()
            if (!shouldContinue()) return null
            val length = minOf(step, total - written)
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

    /**
     * Extracts an embedded JPEG preview from a RAW file. [fastOnly] picks the mid-size preview (clearly smaller
     * than the largest embedded preview, e.g. Z6II 1620×1080) for instant display; otherwise the largest
     * embedded preview (e.g. Z6II 6048×4024) is read. Progress is 0..1 while the preview range streams in.
     */
    private fun rawEmbeddedPreview(
        client: NikonCameraClient,
        media: CameraMedia,
        onProgress: (Float) -> Unit,
        fastOnly: Boolean,
    ): ViewerImageData? {
        val size = media.size.takeIf { it > 0 } ?: Long.MAX_VALUE
        val head = client.readPreviewHead(media, DirectPreviewParser.PREVIEW_HEAD_BYTES) ?: return null
        val rawExif = ExifReader.read(head)
        val ranges = DirectPreviewParser.findEmbeddedJpegs(head)
        val pick = if (fastOnly) {
            DirectPreviewParser.pickRawFastPreview(ranges, size)
        } else {
            DirectPreviewParser.pickLargestJpeg(ranges, size)
        } ?: return null
        val len = pick.last - pick.first + 1
        val bytes = if (pick.last < head.size) {
            head.copyOfRange(pick.first.toInt(), (pick.last + 1).toInt())
        } else {
            client.readRangeWithProgress(media, pick.first, len.toInt(), 25_000, onProgress) ?: return null
        }
        val jpeg = extractJpeg(bytes) ?: bytes.takeIf { b -> isJpeg(b) } ?: return null
        if (!fastOnly) onProgress(1f)
        val jpegHasExif = ExifReader.hasExif(jpeg)
        val jpegExif = if (jpegHasExif) ExifReader.read(jpeg).takeIf { it != PhotoExif() } else null
        var exif = jpegExif?.withFallback(rawExif) ?: rawExif
        if (!fastOnly && exif.pixelWidth == null) {
            // NEF ExifIFD omits PixelX/YDimension: take the full-size embedded preview's actual dimensions.
            jpegDimensions(jpeg)?.let { (w, h) -> exif = exif.copy(pixelWidth = w, pixelHeight = h) }
        }
        return ViewerImageData(jpeg, exif, fullResolution = !fastOnly)
    }

    private fun LongRange.length(): Long = last - first + 1

    // ---------------------------------------------------------------- remote control

    private suspend fun remoteCall(block: (RemoteControlClient) -> RemoteOpResult): RemoteOpResult = withContext(Dispatchers.IO) {
        val client = activeClient ?: return@withContext RemoteOpResult(false, PtpRc.SESSION_NOT_OPEN, "相机未连接")
        try {
            block(RemoteControlClient(client, log))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RemoteOpResult(false, PtpRc.GENERAL_ERROR, e.message ?: "与相机的通信失败")
        }
    }

    /** Reads the supported exposure properties (DevicePropDesc/0xD100); null when the link is unavailable. */
    suspend fun remoteProperties(): List<RemotePropertyState>? = withContext(Dispatchers.IO) {
        val client = activeClient ?: return@withContext null
        try {
            RemoteControlClient(client, log).loadProperties()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun remoteSetProperty(code: Int, value: Long): RemoteOpResult =
        remoteCall { it.setProperty(code, value) }

    suspend fun remoteStartLiveView(): RemoteOpResult = remoteCall { it.startLiveView() }

    suspend fun remoteStopLiveView() {
        withContext(Dispatchers.IO) {
            val client = activeClient ?: return@withContext
            runCatching { RemoteControlClient(client, log).endLiveView() }
        }
    }

    suspend fun remoteLiveViewFrame(): LiveFrameResult = withContext(Dispatchers.IO) {
        val client = activeClient ?: return@withContext LiveFrameResult(PtpRc.SESSION_NOT_OPEN, null, "相机未连接")
        try {
            RemoteControlClient(client, log).fetchLiveView()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LiveFrameResult(PtpRc.GENERAL_ERROR, null, e.message ?: "实时取景读取失败")
        }
    }

    suspend fun remoteAfDrive(): RemoteOpResult = remoteCall { it.afDrive() }

    suspend fun remoteTouchFocus(normalizedX: Float, normalizedY: Float, frame: LiveViewFrame?): RemoteOpResult =
        remoteCall { it.touchFocus(normalizedX, normalizedY, frame) }

    suspend fun remoteCapture(autofocus: Boolean): RemoteOpResult = remoteCall { it.capture(autofocus) }

    suspend fun remoteStartMovie(): RemoteOpResult = remoteCall { it.startMovie() }

    suspend fun remoteStopMovie(): RemoteOpResult = remoteCall { it.stopMovie() }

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
