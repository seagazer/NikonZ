package com.seagazer.nikz

import android.animation.ValueAnimator
import android.app.Application
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.Stable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.seagazer.nikz.connection.CameraEndpoint
import com.seagazer.nikz.connection.CameraSessionManager
import com.seagazer.nikz.connection.CameraState
import com.seagazer.nikz.data.LocalCopyMatcher
import com.seagazer.nikz.data.LocalMedia
import com.seagazer.nikz.data.ThemeMode
import com.seagazer.nikz.data.ThumbnailStore
import com.seagazer.nikz.discovery.LocalSubnet
import com.seagazer.nikz.discovery.WifiNetworks
import com.seagazer.nikz.protocol.CameraMedia
import com.seagazer.nikz.protocol.MediaKind
import com.seagazer.nikz.protocol.PairingPrompt
import com.seagazer.nikz.protocol.PhotoExif
import com.seagazer.nikz.remote.RemoteControlManager
import com.seagazer.nikz.remote.RemotePhase
import com.seagazer.nikz.remote.RemoteUiState
import com.seagazer.nikz.transfer.TransferEngine
import com.seagazer.nikz.transfer.TransferSnapshot
import com.seagazer.nikz.transfer.TransferStatus
import com.seagazer.nikz.transfer.TransferTask
import com.seagazer.nikz.usb.UsbCameraDevice
import com.seagazer.nikz.usb.UsbCameraEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

enum class MainTab { CONNECT, CAMERA, REMOTE, TRANSFER, LOCAL }

enum class MediaFilter(val label: String) {
    ALL("全部"), PHOTO("照片"), RAW("RAW"), VIDEO("视频");
}

data class DiscoveryUiState(
    val scanning: Boolean = false,
    val status: String = "",
    val subnets: List<LocalSubnet> = emptyList(),
    val found: List<CameraEndpoint> = emptyList(),
)

data class CameraViewerState(
    val cameraKey: String,
    val items: List<CameraMedia>,
    val index: Int,
) {
    val current: CameraMedia get() = items[index]
}

data class LocalViewerState(
    val items: List<LocalMedia>,
    val index: Int,
) {
    val current: LocalMedia get() = items[index]
}

/**
 * In-app viewer image state for one item. [bitmap] is the base display decode (fast embedded preview or full
 * image, ≤1920 px — enough for a 1:1 fitted view on phone screens), [hdBitmap] the full-resolution decode used
 * while zoomed (visible page only), [thumb] the cached grid placeholder. [loading] is true until the first
 * sharp image is available (placeholder shown); [upgrading] is true while the full original is fetched/decoded
 * in the background; [settled] marks that no further stage will run for this item.
 */
data class ViewerImage(
    val bitmap: ImageBitmap? = null,
    val hdBitmap: ImageBitmap? = null,
    val thumb: ImageBitmap? = null,
    val loading: Boolean = true,
    val progress: Float? = null,
    val error: String? = null,
    val exif: PhotoExif? = null,
    val fullResolution: Boolean = false,
    val upgrading: Boolean = false,
    val upgradeProgress: Float? = null,
    val settled: Boolean = false,
)

sealed interface ViewerState {
    data class Camera(val state: CameraViewerState) : ViewerState
    data class Local(val state: LocalViewerState) : ViewerState
}

@Stable
class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as NikonStApp).container
    val session: CameraSessionManager = container.session
    private val transfer: TransferEngine = container.transfer
    private val prefs = container.prefs
    private val gallery = container.gallery
    private val thumbnails = container.thumbnails
    private val discoveryClient = container.discovery
    private val usbCamera = container.usb

    val sessionState: StateFlow<CameraState> = session.state
    val transferSnapshot: StateFlow<TransferSnapshot> = transfer.snapshot

    private val _tab = MutableStateFlow(MainTab.CONNECT)
    val tab: StateFlow<MainTab> = _tab.asStateFlow()

    private val _discovery = MutableStateFlow(DiscoveryUiState())
    val discovery: StateFlow<DiscoveryUiState> = _discovery.asStateFlow()

    private val _localMedia = MutableStateFlow<List<LocalMedia>>(emptyList())
    val localMedia: StateFlow<List<LocalMedia>> = _localMedia.asStateFlow()
    private val _localLoading = MutableStateFlow(false)
    val localLoading: StateFlow<Boolean> = _localLoading.asStateFlow()
    private val _localThumbs = MutableStateFlow<Map<Long, ImageBitmap>>(emptyMap())
    val localThumbs: StateFlow<Map<Long, ImageBitmap>> = _localThumbs.asStateFlow()
    private val localThumbsFailed: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    private val _cameraThumbs = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())
    val cameraThumbs: StateFlow<Map<String, ImageBitmap>> = _cameraThumbs.asStateFlow()
    private val cameraThumbsFailed = MutableStateFlow<Set<String>>(emptySet())

    private val _selection = MutableStateFlow<Set<Long>>(emptySet())
    val selection: StateFlow<Set<Long>> = _selection.asStateFlow()

    private val _mediaFilter = MutableStateFlow(MediaFilter.ALL)
    val mediaFilter: StateFlow<MediaFilter> = _mediaFilter.asStateFlow()

    private val _viewer = MutableStateFlow<ViewerState?>(null)
    val viewer: StateFlow<ViewerState?> = _viewer.asStateFlow()

    private val _viewerImages = MutableStateFlow<Map<String, ViewerImage>>(emptyMap())
    val viewerImages: StateFlow<Map<String, ViewerImage>> = _viewerImages.asStateFlow()

    private val _pairingError = MutableStateFlow<String?>(null)
    val pairingError: StateFlow<String?> = _pairingError.asStateFlow()

    private val _showSettings = MutableStateFlow(false)
    val showSettings: StateFlow<Boolean> = _showSettings.asStateFlow()

    private val _themeMode = MutableStateFlow(prefs.themeMode)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _localTimeline = MutableStateFlow(prefs.localTimeline)
    val localTimeline: StateFlow<Boolean> = _localTimeline.asStateFlow()

    private val _thumbEpoch = MutableStateFlow(0)
    val thumbEpoch: StateFlow<Int> = _thumbEpoch.asStateFlow()

    private val _lastEndpoint = MutableStateFlow<CameraEndpoint?>(prefs.loadLastEndpoint())
    val lastEndpoint: StateFlow<CameraEndpoint?> = _lastEndpoint.asStateFlow()

    private val _usbCameras = MutableStateFlow<List<UsbCameraDevice>>(emptyList())
    val usbCameras: StateFlow<List<UsbCameraDevice>> = _usbCameras.asStateFlow()
    private val _usbPendingDeviceId = MutableStateFlow<Int?>(null)
    val usbPendingDeviceId: StateFlow<Int?> = _usbPendingDeviceId.asStateFlow()

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val uiMessages: SharedFlow<String> = _uiMessages.asSharedFlow()

    val sessionMessages: SharedFlow<String> get() = session.messages

    private val remoteControl = RemoteControlManager(
        scope = viewModelScope,
        session = session,
        isTransferBusy = { transfer.snapshot.value.isTransferring },
        onCaptured = { refreshCamera() },
        onToast = { message -> toast(message) },
    )
    val remoteState: StateFlow<RemoteUiState> = remoteControl.state
    val remoteFrame: StateFlow<ImageBitmap?> = remoteControl.frame

    private val thumbSemaphore = Semaphore(2)
    private val localSemaphore = Semaphore(3)
    private var scanJob: Job? = null
    private var mdnsClose: Closeable? = null
    private val viewerImageLock = Any()
    private var viewerWanted: List<ViewerTarget> = emptyList()
    private var viewerWorker: Job? = null
    private var viewerReleaseJob: Job? = null
    private var autoConnectKey: String? = null
    private var pendingNavigateOnConnect = false
    private var localRefreshJob: Job? = null
    private var localRefreshSeq = 0
    private var localCopyIndex: LocalCopyMatcher<LocalMedia>? = null
    private var localCopyIndexSource: List<LocalMedia>? = null
    // Opening a local photo plays a 320 ms shared-bounds transition over the grid thumbnail. The sharp
    // decode starts immediately on the IO thread, but its state update is held until the transition settles
    // (bitmap upload/recomposition mid-morph caused a visible hitch) and neighbour prefetch/HD upgrade waits
    // a little longer. Swiping cancels both gates.
    @Volatile private var viewerGateUntilMs = 0L
    @Volatile private var viewerPrefetchGateUntilMs = 0L

    private data class ViewerTarget(
        val key: String,
        val cameraKey: String? = null,
        val camera: CameraMedia? = null,
        val local: LocalMedia? = null,
    )

    companion object {
        private const val VIEWER_MAX_DIM = 1920
        private const val MAX_VIEWER_IMAGES = 3
        private const val UPGRADE_DWELL_MS = 400L
        private const val VIEWER_RELEASE_DELAY_MS = 450L
        // 320 ms shared-bounds morph + up to one frame of start latency.
        private const val VIEWER_TRANSITION_SETTLE_MS = 360L
        private const val VIEWER_PREFETCH_DELAY_MS = 700L
        private const val LOCAL_THUMB_REQUEST_PX = 360
        private const val LOCAL_REFRESH_MIN_VISIBLE_MS = 400L
    }

    init {
        // Keep the observed thumbnail maps in lock-step with the LRU: an evicted bitmap must not stay pinned
        // in a second map, and Compose readers only observe the keys that actually changed.
        thumbnails.onLocalEvicted = { id ->
            _localThumbs.update { old -> if (old.containsKey(id)) old - id else old }
        }
        thumbnails.onCameraEvicted = { key ->
            _cameraThumbs.update { old -> if (old.containsKey(key)) old - key else old }
        }
        viewModelScope.launch {
            usbCamera.cameras.collect { list ->
                val hadNone = _usbCameras.value.isEmpty()
                _usbCameras.value = list
                if (list.isNotEmpty() && hadNone) {
                    // A USB camera is attached: Wi-Fi controls are locked, so drop any Wi-Fi scan and its results.
                    scanJob?.cancel()
                    scanJob = null
                    runCatching { mdnsClose?.close() }
                    mdnsClose = null
                    autoConnectKey = null
                    _discovery.value = DiscoveryUiState()
                }
            }
        }
        viewModelScope.launch {
            usbCamera.events.collect { event ->
                if (event is UsbCameraEvent.Detached) {
                    // Closing the USB pipe may wait for an in-flight bulkTransfer; keep it off the main thread.
                    withContext(Dispatchers.IO) { session.onUsbDeviceDetached(event.deviceId) }
                }
            }
        }
        viewModelScope.launch {
            var lastConnectedCameraKey: String? = null
            session.state.collect { state ->
                if (state is CameraState.Connected) {
                    val newConnection = lastConnectedCameraKey != state.cameraKey
                    lastConnectedCameraKey = state.cameraKey
                    if (newConnection) {
                        cameraThumbsFailed.value = emptySet()
                        refreshLocal()
                    }
                    if (!state.endpoint.isUsb) _lastEndpoint.value = state.endpoint
                    if (pendingNavigateOnConnect) {
                        pendingNavigateOnConnect = false
                        _tab.value = MainTab.CAMERA
                    }
                    val handles = state.listing.items.map { it.handle }.toSet()
                    _selection.update { sel ->
                        val filtered = sel.filter { it in handles }.toSet()
                        if (filtered.size == sel.size) sel else filtered
                    }
                    // Reconnected while the remote tab is visible: restart live view.
                    if (_tab.value == MainTab.REMOTE && remoteControl.state.value.phase == RemotePhase.IDLE) {
                        remoteControl.enter()
                    }
                } else {
                    lastConnectedCameraKey = null
                    _pairingError.value = null
                    if (state !is CameraState.Reconnecting && state !is CameraState.PairingConfirming) {
                        _selection.value = emptySet()
                    }
                    remoteControl.abort()
                }
            }
        }
        viewModelScope.launch {
            var previousDone = emptySet<String>()
            transfer.snapshot.collect { snap ->
                var newlyDone = false
                val done = HashSet<String>()
                for (task in snap.tasks) {
                    if (task.status == TransferStatus.COMPLETED) {
                        done.add(task.id)
                        if (task.id !in previousDone) newlyDone = true
                    }
                }
                if (newlyDone) refreshLocal()
                previousDone = done
            }
        }
        viewModelScope.launch {
            _localMedia.collect { list ->
                val connected = session.state.value as? CameraState.Connected ?: return@collect
                val matcher = localIndex()
                val downloadedHandles = connected.listing.items
                    .asSequence()
                    .filter { media -> matcher.find(media.size, media.fileName) != null }
                    .map { it.handle }
                    .toSet()
                if (downloadedHandles.isNotEmpty()) _selection.update { it - downloadedHandles }
            }
        }
        viewModelScope.launch {
            combine(transfer.snapshot, remoteControl.state) { snap, remote -> snap.isTransferring || remote.liveViewActive }
                .distinctUntilChanged()
                .collect { needLock ->
                    // Key off the session endpoint (not Connected) so a Wi-Fi reconnect mid-transfer keeps the lock.
                    val usb = session.lastEndpoint?.isUsb == true
                    if (needLock && !usb) {
                        container.wifiPerfLock.acquire()
                    } else {
                        container.wifiPerfLock.release()
                    }
                }
        }
        // The local gallery is queried lazily when the Local/Camera tabs are shown (switchTab), after a new
        // connection, and when a transfer completes; launching does not run MediaStore work while the user
        // is interacting with the connect page.
        // App launch never scans by itself: connecting is an explicit user action (搜索相机 / 上次连接 / USB).
    }

    override fun onCleared() {
        container.wifiPerfLock.release()
        super.onCleared()
    }

    // ---------------------------------------------------------------- navigation

    fun switchTab(target: MainTab) {
        val previous = _tab.value
        if (previous == MainTab.REMOTE && target != MainTab.REMOTE) remoteControl.leave()
        _tab.value = target
        if (target == MainTab.REMOTE && session.state.value is CameraState.Connected) remoteControl.enter()
        if (target == MainTab.LOCAL || target == MainTab.CAMERA) refreshLocal()
    }

    // ---------------------------------------------------------------- remote control

    fun startRemoteLiveView() = remoteControl.restartLiveView()
    fun refreshRemoteProperties() = remoteControl.refreshProperties()
    fun setRemoteProperty(code: Int, value: Long) = remoteControl.setProperty(code, value)
    fun remoteAfDrive() = remoteControl.afDrive()
    fun tapRemoteFocus(normalizedX: Float, normalizedY: Float) = remoteControl.tapFocus(normalizedX, normalizedY)
    fun captureRemote() = remoteControl.capture()
    fun toggleRemoteRecording() = remoteControl.toggleRecording()
    fun toggleRemoteAutoFocus() = remoteControl.toggleAutoFocus()
    fun cycleRemoteSelfTimer() = remoteControl.cycleSelfTimer()

    // ---------------------------------------------------------------- discovery

    fun startScan(autoConnect: Boolean = true) {
        val state = session.state.value
        if (state is CameraState.Connected || state is CameraState.Connecting || state.isPairingFlow()) return
        // A detected USB camera owns the connection entry: Wi-Fi scanning is unavailable until it is unplugged.
        if (_usbCameras.value.isNotEmpty()) return
        scanJob?.cancel()
        runCatching { mdnsClose?.close() }
        mdnsClose = null
        autoConnectKey = null
        _discovery.value = DiscoveryUiState(scanning = true, status = "正在检测本机网络接口…")
        scanJob = viewModelScope.launch {
            var mdns: Closeable? = null
            try {
                val subnets = withContext(Dispatchers.Default) { discoveryClient.localSubnets() }
                val wifi = runCatching { WifiNetworks.describe(getApplication()) }.getOrDefault("")
                Log.i(
                    "NikonSt",
                    "scan subnets=" + subnets.joinToString { "${it.iface}:${it.localIp}/${it.prefixLength}" } +
                        if (wifi.isNotBlank()) " [$wifi]" else "",
                )
                _discovery.update { it.copy(subnets = subnets) }
                if (subnets.isEmpty()) {
                    _discovery.update { it.copy(status = "未检测到可用的 Wi-Fi 网络，请先在系统设置中连接相机 Wi-Fi，或改用 USB 数据线连接相机") }
                }
                // Camera Wi-Fi AP primary path: dial the camera's Wi-Fi gateway with the real PTP/IP handshake.
                // A bare TCP probe (as subnet scanning does) can hold a Nikon body's single PTP/IP client slot, after
                // which the real InitCommandRequest is ignored and the camera leaves Wi-Fi mode after ~5 seconds.
                val apEndpoint = if (subnets.isNotEmpty()) {
                    runCatching { WifiNetworks.cameraApEndpoint(getApplication()) }.getOrNull()
                } else null
                if (apEndpoint != null && autoConnect) {
                    Log.i("NikonSt", "ap direct ${apEndpoint.host}:${apEndpoint.port} local=${apEndpoint.localAddress ?: "-"}")
                    _discovery.update { it.copy(status = "检测到相机 Wi-Fi，正在直接连接相机…") }
                    pendingNavigateOnConnect = true
                    session.connect(apEndpoint, manualPairing = false)
                    val result = session.state.value
                    if (result is CameraState.Connected || result is CameraState.PairingRequired) {
                        _discovery.update { it.copy(scanning = false, found = listOf(apEndpoint), status = "已连接相机") }
                        return@launch
                    }
                    val failureText = (result as? CameraState.Failed)?.message.orEmpty()
                    if (!looksLikeNoPtpService(failureText)) {
                        _discovery.update { it.copy(scanning = false, status = failureText.ifBlank { "连接相机失败" }) }
                        return@launch
                    }
                    Log.i("NikonSt", "ap gateway has no PTP service ($failureText); falling back to mDNS/scan")
                    _discovery.update { it.copy(status = "正在搜索相机…") }
                }
                mdns = runCatching { discoveryClient.startMdns { endpoint -> onDiscovered(endpoint, autoConnect) } }.getOrNull()
                mdnsClose = mdns
                if (subnets.isNotEmpty()) {
                    val hit = discoveryClient.scanFirstSubnet(subnets, progress = { msg ->
                        _discovery.update { it.copy(status = msg) }
                    }, isActive = { isActive })
                    if (hit != null) onDiscovered(hit, autoConnect)
                }
                val waitUntil = System.currentTimeMillis() + if (_discovery.value.found.isEmpty()) 2_000 else 250
                while (isActive && System.currentTimeMillis() < waitUntil && _discovery.value.found.isEmpty()) delay(80)
                _discovery.update {
                    it.copy(
                        scanning = false,
                        status = if (it.found.isEmpty()) "未发现相机。请确认手机已连接相机 Wi-Fi（相机屏幕显示的 SSID）且相机停留在 Wi-Fi 等待连接画面，或改用 USB 数据线连接相机" else "已发现相机",
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _discovery.update { it.copy(scanning = false, status = "搜索失败：${e.message ?: "未知错误"}") }
            } finally {
                runCatching { mdns?.close() }
                if (mdnsClose === mdns) mdnsClose = null
            }
        }
    }

    /** The gateway had no reachable PTP/IP service (TCP never connected), so mDNS/subnet scan can follow safely. */
    private fun looksLikeNoPtpService(message: String): Boolean =
        listOf("ECONNREFUSED", "Connection refused", "failed to connect to", "ETIMEDOUT").any {
            message.contains(it, ignoreCase = true)
        }

    private fun CameraState.isPairingFlow(): Boolean = this is CameraState.PairingRequired || this is CameraState.PairingConfirming

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        runCatching { mdnsClose?.close() }
        mdnsClose = null
        _discovery.update { it.copy(scanning = false, status = if (it.found.isEmpty()) "已停止搜索" else it.status) }
    }

    private fun onDiscovered(endpoint: CameraEndpoint, autoConnect: Boolean) {
        Log.i("NikonSt", "discovered ${endpoint.host}:${endpoint.port} source=${endpoint.source} local=${endpoint.localAddress ?: "-"}")
        val key = "${endpoint.host}:${endpoint.port}:${endpoint.source == "mdns"}"
        val already = _discovery.value.found.any { it.host == endpoint.host && it.port == endpoint.port }
        if (!already) {
            _discovery.update { it.copy(found = it.found + endpoint, status = "已发现相机") }
        }
        if (!autoConnect) return
        val state = session.state.value
        if (state is CameraState.Idle || state is CameraState.Failed) {
            if (autoConnectKey == null) {
                autoConnectKey = key
                connectTo(endpoint)
            }
        }
    }

    fun connectTo(endpoint: CameraEndpoint) {
        Log.i("NikonSt", "connectTo ${endpoint.logLabel} local=${endpoint.localAddress ?: "-"} source=${endpoint.source} link=${endpoint.link}")
        scanJob?.cancel()
        scanJob = null
        runCatching { mdnsClose?.close() }
        mdnsClose = null
        _discovery.update { it.copy(scanning = false) }
        pendingNavigateOnConnect = true
        viewModelScope.launch {
            session.connect(endpoint, manualPairing = false)
        }
    }

    /**
     * USB connection entry (Connect page USB button / detected-device card). When permission is not granted
     * yet the system dialog is shown first, then the session connects over PTP/USB.
     */
    fun connectUsb(deviceId: Int? = null) {
        val state = session.state.value
        if (state is CameraState.Connected || state is CameraState.Connecting || state is CameraState.Reconnecting ||
            state is CameraState.PairingRequired || state is CameraState.PairingConfirming
        ) return
        if (_usbPendingDeviceId.value != null) return
        val devices = _usbCameras.value
        val target = if (deviceId != null) {
            devices.firstOrNull { it.deviceId == deviceId }
        } else {
            devices.firstOrNull { it.isNikon } ?: devices.firstOrNull()
        }
        if (target == null) {
            toast("未检测到 USB 相机：请用支持数据传输的 USB 数据线连接相机与手机并打开相机电源，或改用 Wi-Fi 连接相机")
            return
        }
        _usbPendingDeviceId.value = target.deviceId
        Log.i("NikonSt", "usb connect requested device=${target.deviceId} ${target.deviceName} vid=0x%04X pid=0x%04X".format(target.vendorId, target.productId))
        usbCamera.requestPermission(target.deviceId) { granted ->
            _usbPendingDeviceId.value = null
            if (!granted) {
                toast("未获得 USB 访问授权或设备已断开，无法连接相机；请重新插拔数据线后允许授权，或改用 Wi-Fi 连接")
                return@requestPermission
            }
            val fresh = _usbCameras.value.firstOrNull { it.deviceId == target.deviceId } ?: target
            connectTo(usbCamera.endpointFor(fresh))
        }
    }

    fun retryLastOrScan() {
        val ep = session.lastEndpoint ?: _lastEndpoint.value
        if (ep != null && session.state.value is CameraState.Failed) {
            connectTo(ep)
        } else {
            startScan(autoConnect = true)
        }
    }

    fun connectFound(endpoint: CameraEndpoint) = connectTo(endpoint)

    // ---------------------------------------------------------------- connection controls

    fun disconnect() {
        stopScan()
        pendingNavigateOnConnect = false
        closeViewer()
        _viewerImages.value = emptyMap()
        remoteControl.abort()
        session.disconnect()
        _tab.value = MainTab.CONNECT
    }

    fun rePair() {
        val state = session.state.value as? CameraState.Connected ?: return
        // PTP/USB has no host pairing handshake: simply reconnect.
        if (state.endpoint.isUsb) {
            connectTo(state.endpoint)
            return
        }
        pendingNavigateOnConnect = true
        viewModelScope.launch {
            session.connect(state.endpoint, manualPairing = true)
        }
    }

    /** Re-opens the last endpoint and probes host pairing before anything else (used from the error card). */
    fun rePairFailed() {
        val ep = session.lastEndpoint ?: _lastEndpoint.value ?: return
        if (ep.isUsb) {
            connectTo(ep)
            return
        }
        scanJob?.cancel()
        scanJob = null
        runCatching { mdnsClose?.close() }
        mdnsClose = null
        _discovery.update { it.copy(scanning = false) }
        pendingNavigateOnConnect = true
        viewModelScope.launch {
            session.connect(ep, manualPairing = true)
        }
    }

    fun submitPairing(input: String?) {
        val state = session.state.value as? CameraState.PairingRequired ?: return
        val prompt = state.prompt
        if (prompt is PairingPrompt.EnterCode) {
            if (input?.trim() != prompt.code) {
                _pairingError.value = "验证码与相机屏幕上显示的不一致，请重新输入"
                return
            }
        }
        _pairingError.value = null
        viewModelScope.launch {
            val ok = session.confirmPairing(input?.trim())
            if (!ok && session.state.value is CameraState.PairingRequired) {
                _pairingError.value = "配对未完成，请重试"
            }
        }
    }

    fun cancelPairing() {
        _pairingError.value = null
        session.cancelPairing()
    }

    fun refreshCamera() {
        cameraThumbsFailed.value = emptySet()
        _thumbEpoch.update { it + 1 }
        viewModelScope.launch { session.refreshMedia() }
    }
    // ---------------------------------------------------------------- thumbnails

    fun thumbKey(cameraKey: String, media: CameraMedia): String = "$cameraKey|${media.handle}|${media.size}"

    /**
     * Suspending, composition-scoped camera thumbnail load. Called from the cell's LaunchedEffect so a cell
     * scrolling off cancels its queued request instead of piling hundreds of PTP fetches onto the serial
     * camera channel; a fetch that already owns the semaphore finishes (NonCancellable) and caches its bytes.
     */
    suspend fun requestThumb(media: CameraMedia) {
        val connected = session.state.value as? CameraState.Connected ?: return
        val key = thumbKey(connected.cameraKey, media)
        if (_cameraThumbs.value.containsKey(key) || cameraThumbsFailed.value.contains(key)) return
        thumbnails.getThumb(key)?.let { bmp ->
            putCameraThumb(key, bmp)
            return
        }
        thumbSemaphore.withPermit {
            if (!currentCoroutineContext().isActive) return@withPermit
            if (_cameraThumbs.value.containsKey(key) || cameraThumbsFailed.value.contains(key)) return@withPermit
            thumbnails.getThumb(key)?.let { putCameraThumb(key, it); return@withPermit }
            while (transfer.snapshot.value.isTransferring) delay(300)
            withContext(NonCancellable) {
                // The camera's 640px large thumbnail has no EXIF; orientation comes from the original's header.
                val bmp = runCatching {
                    thumbnails.loadCameraThumb(
                        key = key,
                        orientationFetcher = { session.fetchOrientation(media) },
                        fetcher = { session.fetchThumbnail(media) },
                    )
                }.getOrNull()
                if (bmp != null) {
                    putCameraThumb(key, bmp)
                } else {
                    cameraThumbsFailed.update { it + key }
                }
            }
        }
    }

    /**
     * Suspending, composition-scoped local thumbnail load with the same cancel-on-scroll-away semantics as
     * [requestThumb]. Decodes that already started finish and land in the cache so scrolling back is instant.
     */
    suspend fun requestLocalThumb(local: LocalMedia) {
        if (_localThumbs.value.containsKey(local.id) || localThumbsFailed.contains(local.id)) return
        thumbnails.getLocal(local.id)?.let { bmp ->
            putLocalThumbMap(local.id, bmp)
            return
        }
        localSemaphore.withPermit {
            if (!currentCoroutineContext().isActive) return@withPermit
            if (_localThumbs.value.containsKey(local.id) || localThumbsFailed.contains(local.id)) return@withPermit
            thumbnails.getLocal(local.id)?.let { putLocalThumbMap(local.id, it); return@withPermit }
            withContext(NonCancellable) {
                val bmp = runCatching {
                    gallery.loadThumbnail(local.uri, LOCAL_THUMB_REQUEST_PX, local.mimeType, local.isRaw)
                }.getOrNull()
                if (bmp != null) {
                    thumbnails.putLocalThumb(local.id, bmp)
                    putLocalThumbMap(local.id, bmp)
                } else {
                    localThumbsFailed.add(local.id)
                }
            }
        }
    }

    private fun putCameraThumb(key: String, bitmap: ImageBitmap) {
        // ThumbnailStore.loadCameraThumb already placed the bitmap in its LRU; mirror it into the observed map.
        _cameraThumbs.update { old -> if (old[key] === bitmap) old else old + (key to bitmap) }
    }

    private fun putLocalThumbMap(id: Long, bitmap: ImageBitmap) {
        _localThumbs.update { old -> if (old[id] === bitmap) old else old + (id to bitmap) }
    }

    // ---------------------------------------------------------------- selection & downloads

    fun setFilter(filter: MediaFilter) {
        _mediaFilter.value = filter
        _selection.value = emptySet()
    }

    fun toggleSelect(media: CameraMedia) {
        val connected = session.state.value as? CameraState.Connected ?: return
        if (isDownloaded(connected.cameraKey, media)) return
        _selection.update { if (media.handle in it) it - media.handle else it + media.handle }
    }

    fun clearSelection() {
        _selection.value = emptySet()
    }

    fun selectAll(visible: List<CameraMedia>) {
        val connected = session.state.value as? CameraState.Connected ?: return
        _selection.value = visible.filterNot { isDownloaded(connected.cameraKey, it) }.map { it.handle }.toSet()
    }

    fun filteredMedia(items: List<CameraMedia>, filter: MediaFilter): List<CameraMedia> = when (filter) {
        MediaFilter.ALL -> items
        MediaFilter.PHOTO -> items.filter { it.kind == MediaKind.PHOTO }
        MediaFilter.RAW -> items.filter { it.kind == MediaKind.RAW }
        MediaFilter.VIDEO -> items.filter { it.kind == MediaKind.VIDEO }
    }

    fun downloadSelected(visibleItems: List<CameraMedia>) {
        val connected = session.state.value as? CameraState.Connected ?: return
        val selected = visibleItems.filter { it.handle in _selection.value }
        if (selected.isEmpty()) return
        enqueueAndOpen(selected, connected.cameraKey)
    }

    fun downloadSingle(media: CameraMedia) {
        val connected = session.state.value as? CameraState.Connected ?: return
        if (isDownloaded(connected.cameraKey, media)) {
            toast("已下载：${media.fileName}，可在「本地」查看")
            return
        }
        // A completed record whose local copy was deleted is stale: drop it so the file can be downloaded again.
        transfer.remove(TransferEngine.taskId(connected.cameraKey, media))
        val added = transfer.enqueue(listOf(media), connected.cameraKey)
        if (added > 0) toast("已加入传输队列：${media.fileName}") else toast("已在队列：${media.fileName}")
    }

    private fun enqueueAndOpen(items: List<CameraMedia>, cameraKey: String) {
        val fresh = items.filterNot { isDownloaded(cameraKey, it) }
        val skipped = items.size - fresh.size
        _selection.value = emptySet()
        if (fresh.isEmpty()) {
            toast("所选照片均已下载，无需重复下载")
            return
        }
        fresh.forEach { transfer.remove(TransferEngine.taskId(cameraKey, it)) }
        val added = transfer.enqueue(fresh, cameraKey)
        if (added > 0) {
            _tab.value = MainTab.TRANSFER
            if (skipped > 0) toast("已跳过 $skipped 个已下载文件")
        } else {
            toast("所选照片已在队列或已下载")
        }
    }

    fun retryTask(id: String) = transfer.retry(id)
    fun pauseTask(id: String) = transfer.pause(id)
    fun resumeTask(id: String) = transfer.resume(id)
    fun cancelTask(id: String) = transfer.cancel(id)
    fun removeTask(id: String) = transfer.remove(id)
    fun retryAllFailed() {
        transfer.retryAllFailed()
    }
    fun clearFinishedTasks() {
        transfer.clearFinished()
        _tab.value = MainTab.TRANSFER
    }

    /**
     * Downloaded means a matching local copy exists in Pictures/NikonST, or a completed task record is still
     * current (covers the brief publish → local-list refresh gap). Completed records are dropped as soon as
     * the local file is deleted, so deleting it makes the camera item downloadable again.
     */
    fun isDownloaded(cameraKey: String, media: CameraMedia): Boolean =
        localCopyOf(media) != null || transfer.isCompleted(TransferEngine.taskId(cameraKey, media))

    /** Same check against a caller-held completed-task set (avoids locking TransferEngine per cell). */
    fun isDownloaded(cameraKey: String, media: CameraMedia, completedTaskIds: Set<String>): Boolean =
        localCopyOf(media) != null || TransferEngine.taskId(cameraKey, media) in completedTaskIds

    fun localCopyOf(media: CameraMedia): LocalMedia? = localIndex().find(media.size, media.fileName)

    private fun localIndex(): LocalCopyMatcher<LocalMedia> {
        val list = _localMedia.value
        if (localCopyIndexSource === list) localCopyIndex?.let { return it }
        val built = LocalCopyMatcher(list) { it.size to it.displayName }
        localCopyIndex = built
        localCopyIndexSource = list
        return built
    }

    fun matchesMedia(local: LocalMedia, media: CameraMedia): Boolean {
        if (local.size != media.size) return false
        val dot = media.fileName.lastIndexOf('.')
        val base = if (dot > 0) media.fileName.substring(0, dot) else media.fileName
        val ext = if (dot > 0) media.fileName.substring(dot) else ""
        val name = local.displayName
        return name == media.fileName || name == "$base (1)$ext" || (name.startsWith("$base (") && name.endsWith(")" + ext))
    }

    // ---------------------------------------------------------------- local gallery

    /** Silent refresh by default: the full-width progress indicator only appears when the list is empty. */
    fun refreshLocal() = startLocalRefresh(showLoading = false)

    /** Refresh driven by the pull-to-refresh gesture; the indicator stays for a minimum duration. */
    fun refreshLocalWithLoading() {
        localThumbsFailed.clear()
        _thumbEpoch.update { it + 1 }
        startLocalRefresh(showLoading = true)
    }

    private fun startLocalRefresh(showLoading: Boolean) {
        val seq = ++localRefreshSeq
        localRefreshJob?.cancel()
        val show = showLoading || _localMedia.value.isEmpty()
        _localLoading.value = show
        localRefreshJob = viewModelScope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                val completedBefore = transfer.snapshot.value.tasks.filter { it.status == TransferStatus.COMPLETED }
                val list = gallery.query()
                if (seq != localRefreshSeq) return@launch
                val ids = HashSet<Long>(list.size)
                val uris = HashSet<String>(list.size)
                for (item in list) {
                    ids.add(item.id)
                    uris.add(item.uri.toString())
                }
                // The gallery no longer has a file that a completed task published: drop the stale record.
                completedBefore.forEach { task ->
                    val missing = when {
                        task.localMediaId != null -> task.localMediaId !in ids
                        task.localUri != null -> task.localUri !in uris
                        else -> false
                    }
                    if (missing) transfer.remove(task.id)
                }
                val old = _localMedia.value
                if (old != list) {
                    _localMedia.value = list
                    localCopyIndex = null
                    localCopyIndexSource = null
                    localThumbsFailed.clear()
                    pruneLocalThumbs(ids)
                }
            } finally {
                if (showLoading) {
                    val remaining = LOCAL_REFRESH_MIN_VISIBLE_MS - (SystemClock.elapsedRealtime() - startedAt)
                    if (remaining > 0) runCatching { delay(remaining) }
                }
                if (seq == localRefreshSeq) _localLoading.value = false
            }
        }
    }

    private fun pruneLocalThumbs(keepIds: Set<Long>) {
        val stale = _localThumbs.value.keys.filter { it !in keepIds }
        stale.forEach { thumbnails.removeLocal(it) }
        if (localThumbsFailed.isNotEmpty()) localThumbsFailed.retainAll(keepIds)
    }

    fun deleteLocal(local: LocalMedia) {
        viewModelScope.launch {
            val ok = gallery.delete(local)
            if (ok) {
                thumbnails.removeLocal(local.id)
                localThumbsFailed.remove(local.id)
                transfer.snapshot.value.tasks
                    .filter {
                        it.status == TransferStatus.COMPLETED &&
                            (it.localMediaId == local.id || it.localUri == local.uri.toString())
                    }
                    .forEach { transfer.remove(it.id) }
                toast("已删除本地文件：${local.displayName}")
                refreshLocal()
                val cur = _viewer.value
                if (cur is ViewerState.Local && cur.state.current.id == local.id) closeViewer()
            } else {
                toast("删除失败，请重试")
            }
        }
    }

    // ---------------------------------------------------------------- viewer

    fun cameraViewerKey(cameraKey: String, media: CameraMedia): String = "cam|$cameraKey|${media.handle}|${media.size}"

    fun localViewerKey(local: LocalMedia): String = "local|${local.id}|${local.size}"

    fun openCameraViewer(items: List<CameraMedia>, index: Int) {
        val connected = session.state.value as? CameraState.Connected ?: return
        if (items.isEmpty()) return
        val state = CameraViewerState(cameraKey = connected.cameraKey, items = items, index = index.coerceIn(0, items.lastIndex))
        viewerGateUntilMs = 0L
        viewerPrefetchGateUntilMs = 0L
        _viewer.value = ViewerState.Camera(state)
        focusCameraViewer(state.cameraKey, items, state.index)
    }

    fun openLocalViewer(items: List<LocalMedia>, index: Int) {
        if (items.isEmpty()) return
        val state = LocalViewerState(items = items, index = index.coerceIn(0, items.lastIndex))
        // Compose scales transitions by the system animator duration scale, so the settle gates follow it:
        // with animations disabled the gate is zero and the decode result shows as soon as it is ready.
        val motionScale = motionDurationScale()
        val now = SystemClock.elapsedRealtime()
        viewerGateUntilMs = now + (VIEWER_TRANSITION_SETTLE_MS * motionScale).toLong()
        viewerPrefetchGateUntilMs = now + (VIEWER_PREFETCH_DELAY_MS * maxOf(motionScale, 1f)).toLong()
        _viewer.value = ViewerState.Local(state)
        focusLocalViewer(items, state.index)
    }

    private fun motionDurationScale(): Float = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ValueAnimator.getDurationScale()
        } else {
            Settings.Global.getFloat(
                getApplication<Application>().contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }
    }.getOrDefault(1f).coerceAtLeast(0f)

    /** Called by the viewer pager when the visible page changes. */
    fun setViewerIndex(index: Int) {
        when (val cur = _viewer.value) {
            is ViewerState.Camera -> {
                if (index !in cur.state.items.indices) return
                if (cur.state.index != index) _viewer.value = ViewerState.Camera(cur.state.copy(index = index))
                focusCameraViewer(cur.state.cameraKey, cur.state.items, index)
            }
            is ViewerState.Local -> {
                if (index !in cur.state.items.indices) return
                if (cur.state.index != index) {
                    // A real swipe cancels the open gate so the newly visible page loads immediately.
                    viewerGateUntilMs = 0L
                    viewerPrefetchGateUntilMs = 0L
                    _viewer.value = ViewerState.Local(cur.state.copy(index = index))
                }
                focusLocalViewer(cur.state.items, index)
            }
            null -> Unit
        }
    }

    fun retryViewerImage(key: String) {
        val cur = _viewer.value ?: return
        viewerGateUntilMs = 0L
        viewerPrefetchGateUntilMs = 0L
        _viewerImages.update { map ->
            val old = map[key] ?: return@update map
            map + (key to ViewerImage(thumb = old.thumb, loading = true))
        }
        when (cur) {
            is ViewerState.Camera -> focusCameraViewer(cur.state.cameraKey, cur.state.items, cur.state.index)
            is ViewerState.Local -> focusLocalViewer(cur.state.items, cur.state.index)
        }
    }

    private fun focusCameraViewer(cameraKey: String, items: List<CameraMedia>, index: Int) {
        val cur = items.getOrNull(index) ?: return
        val wanted = ArrayList<ViewerTarget>(2)
        wanted.add(ViewerTarget(cameraViewerKey(cameraKey, cur), cameraKey = cameraKey, camera = cur))
        // Prefetch only the next photo: full originals are 10+ MB, so keep background Wi-Fi use bounded.
        items.getOrNull(index + 1)?.let { wanted.add(ViewerTarget(cameraViewerKey(cameraKey, it), cameraKey = cameraKey, camera = it)) }
        focusViewer(wanted)
    }

    private fun focusLocalViewer(items: List<LocalMedia>, index: Int) {
        val cur = items.getOrNull(index) ?: return
        val wanted = ArrayList<ViewerTarget>(3)
        wanted.add(ViewerTarget(localViewerKey(cur), local = cur))
        items.getOrNull(index + 1)?.let { wanted.add(ViewerTarget(localViewerKey(it), local = it)) }
        items.getOrNull(index - 1)?.let { wanted.add(ViewerTarget(localViewerKey(it), local = it)) }
        focusViewer(wanted)
    }

    private fun focusViewer(wanted: List<ViewerTarget>) {
        viewerReleaseJob?.cancel()
        viewerReleaseJob = null
        synchronized(viewerImageLock) {
            viewerWanted = wanted
            val primaryKey = wanted.firstOrNull()?.key
            // Seed placeholders with whatever thumbnails the grids already hold; clear stale errors so reopening retries.
            for (t in wanted) {
                val existing = _viewerImages.value[t.key]
                if (existing == null) {
                    val thumb = when {
                        t.local != null -> _localThumbs.value[t.local.id] ?: thumbnails.getLocal(t.local.id)
                        t.cameraKey != null && t.camera != null -> {
                            val tk = thumbKey(t.cameraKey, t.camera)
                            _cameraThumbs.value[tk] ?: thumbnails.getThumb(tk)
                        }
                        else -> null
                    }
                    putViewerImage(t.key, ViewerImage(thumb = thumb, loading = true))
                } else if (existing.error != null) {
                    putViewerImage(t.key, ViewerImage(thumb = existing.thumb, loading = true))
                }
            }
            // Keep the full-resolution bitmap for the visible page only.
            _viewerImages.update { map ->
                map.mapValues { (k, v) -> if (k != primaryKey && v.hdBitmap != null) v.copy(hdBitmap = null) else v }
            }
            if (viewerWorker?.isActive != true) {
                viewerWorker = viewModelScope.launch { drainViewerQueue() }
            }
        }
    }

    private fun viewerStillWants(key: String): Boolean =
        _viewer.value != null && synchronized(viewerImageLock) { viewerWanted.any { it.key == key } }

    private fun viewerIsPrimary(key: String): Boolean =
        _viewer.value != null && synchronized(viewerImageLock) { viewerWanted.firstOrNull()?.key == key }

    private sealed interface ViewerWork {
        val target: ViewerTarget
        data class Preview(override val target: ViewerTarget) : ViewerWork
        data class Upgrade(override val target: ViewerTarget) : ViewerWork
    }

    /** Wanted pages needing a first sharp image come first; the visible page's full/HD upgrade comes after. */
    private fun nextViewerWork(): ViewerWork? {
        if (_viewer.value == null) return null
        val wanted = viewerWanted
        if (wanted.isEmpty()) return null
        val images = _viewerImages.value
        val transferring = transfer.snapshot.value.isTransferring
        for ((index, t) in wanted.withIndex()) {
            if (index > 0 && transferring) break
            val st = images[t.key]
            if (st == null || st.loading) return ViewerWork.Preview(t)
        }
        val primary = wanted.first()
        val st = images[primary.key]
        if (st != null && st.bitmap != null && !st.loading && !st.settled) return ViewerWork.Upgrade(primary)
        return null
    }

    private suspend fun drainViewerQueue() {
        try {
            while (currentCoroutineContext().isActive && _viewer.value != null) {
                val next = synchronized(viewerImageLock) {
                    val chosen = nextViewerWork()
                    if (chosen == null) {
                        viewerWorker = null
                        null
                    } else {
                        chosen to viewerWorkGateMsLocked(chosen)
                    }
                } ?: break
                val work = next.first
                val waitMs = next.second
                if (waitMs > 0L) {
                    // Poll in short slices so closing the viewer or swiping to another page is never blocked by the gate.
                    delay(minOf(waitMs, 100L))
                    continue
                }
                try {
                    when (work) {
                        is ViewerWork.Preview -> loadViewerPreview(work.target)
                        is ViewerWork.Upgrade -> loadViewerUpgrade(work.target)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    updateViewerState(work.target.key) {
                        if (it.loading) it.copy(loading = false, error = e.message ?: "加载失败", settled = true) else it
                    }
                }
            }
        } finally {
            val job = currentCoroutineContext()[Job]
            synchronized(viewerImageLock) { if (viewerWorker === job) viewerWorker = null }
        }
    }

    private fun gateRemainingMs(untilMs: Long): Long =
        (untilMs - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    /** Prefetch/upgrade work waits out the post-open settle window; the primary preview may start immediately. Caller holds [viewerImageLock]. */
    private fun viewerWorkGateMsLocked(work: ViewerWork): Long {
        val primaryPreview = work is ViewerWork.Preview && work.target.key == viewerWanted.firstOrNull()?.key
        return if (primaryPreview) 0L else gateRemainingMs(viewerPrefetchGateUntilMs)
    }

    private fun putViewerImage(key: String, image: ViewerImage) {
        _viewerImages.update { old ->
            val merged = LinkedHashMap(old)
            merged[key] = image
            if (merged.size > MAX_VIEWER_IMAGES) {
                val keep = synchronized(viewerImageLock) { viewerWanted.map { it.key }.toSet() }
                val iterator = merged.keys.iterator()
                while (merged.size > MAX_VIEWER_IMAGES && iterator.hasNext()) {
                    val k = iterator.next()
                    if (k != key && k !in keep) iterator.remove()
                }
            }
            merged
        }
    }

    private fun updateViewerState(key: String, transform: (ViewerImage) -> ViewerImage) {
        _viewerImages.update { map ->
            val cur = map[key] ?: return@update map
            map + (key to transform(cur))
        }
    }

    private fun markViewerError(key: String, message: String) {
        updateViewerState(key) {
            it.copy(loading = false, progress = null, error = message, upgrading = false, upgradeProgress = null, settled = true)
        }
    }

    private fun markViewerSettled(key: String) {
        updateViewerState(key) {
            if (it.settled && !it.upgrading) it else it.copy(settled = true, upgrading = false, upgradeProgress = null)
        }
    }

    private suspend fun waitTransferIdle(stillWanted: () -> Boolean): Boolean {
        while (transfer.snapshot.value.isTransferring) {
            if (!stillWanted()) return false
            delay(250)
        }
        return stillWanted()
    }

    /**
     * First sharp image for a page. Local copies decode synchronously (≤1920 px). Camera photos try a fast
     * embedded preview (MPF 1620 px JPEG / NEF mid-size preview) first; only when none exists does the full image
     * load directly with placeholder progress.
     */
    private suspend fun loadViewerPreview(target: ViewerTarget) {
        val key = target.key
        val local = target.local ?: target.camera?.let { media -> if (target.cameraKey != null) localCopyOf(media) else null }
        if (local != null) {
            loadLocalPreview(key, local)
            return
        }
        val media = target.camera ?: run { markViewerError(key, "无法加载该文件"); return }
        if (!waitTransferIdle { viewerStillWants(key) }) return
        val preview = session.fetchViewerPreview(media) { viewerStillWants(key) }
        if (preview != null) {
            val bmp = withContext(Dispatchers.Default) { ThumbnailStore.decodeSampled(preview.bytes, VIEWER_MAX_DIM, preview.exif.orientation) }
            if (bmp == null) {
                if (viewerStillWants(key)) markViewerError(key, "无法解码该图片")
                return
            }
            if (!viewerStillWants(key)) return
            updateViewerState(key) {
                it.copy(
                    bitmap = bmp,
                    loading = false,
                    progress = null,
                    error = null,
                    exif = preview.exif,
                    fullResolution = preview.fullResolution,
                    upgrading = false,
                    upgradeProgress = null,
                    settled = preview.fullResolution,
                )
            }
            if (preview.fullResolution && viewerIsPrimary(key)) decodeAndAttachHdFromBytes(key, preview.bytes, preview.exif)
            return
        }
        if (!viewerStillWants(key)) return
        if (!waitTransferIdle { viewerStillWants(key) }) return
        val data = session.fetchViewerFull(
            media = media,
            onProgress = { p -> updateViewerState(key) { if (it.loading) it.copy(progress = p) else it } },
            shouldContinue = { viewerStillWants(key) },
        )
        if (data == null) {
            if (viewerStillWants(key)) markViewerError(key, "无法加载高清预览")
            return
        }
        val bmp = withContext(Dispatchers.Default) { ThumbnailStore.decodeSampled(data.bytes, VIEWER_MAX_DIM, data.exif.orientation) }
        if (bmp == null) {
            if (viewerStillWants(key)) markViewerError(key, "无法解码该图片")
            return
        }
        if (!viewerStillWants(key)) return
        updateViewerState(key) {
            it.copy(
                bitmap = bmp,
                loading = false,
                progress = null,
                error = null,
                exif = data.exif,
                fullResolution = data.fullResolution,
                upgrading = false,
                upgradeProgress = null,
                settled = true,
            )
        }
        if (data.fullResolution && viewerIsPrimary(key)) decodeAndAttachHdFromBytes(key, data.bytes, data.exif)
    }

    private suspend fun loadLocalPreview(key: String, local: LocalMedia) {
        val res = gallery.loadFullImage(local.uri, isRaw = local.isRaw, isVideo = local.isVideo, maxDim = VIEWER_MAX_DIM)
        if (res == null) {
            if (viewerStillWants(key)) markViewerError(key, "无法读取该文件")
            return
        }
        // Hold the bitmap update until the shared-element morph settles so its texture upload and
        // recomposition never land in the middle of the opening animation.
        if (viewerIsPrimary(key)) {
            val remaining = gateRemainingMs(viewerGateUntilMs)
            if (remaining > 0L) delay(remaining)
        }
        if (!viewerStillWants(key)) return
        updateViewerState(key) {
            it.copy(
                bitmap = res.bitmap,
                loading = false,
                progress = null,
                error = null,
                exif = res.exif,
                fullResolution = !local.isVideo,
                upgrading = false,
                upgradeProgress = null,
                settled = local.isVideo,
            )
        }
    }

    /**
     * Background upgrade for the visible page: decode the full-resolution bitmap for zoomed viewing (local
     * copies, already-downloaded camera items) or fetch the full original from the camera (10+ MB JPEG for
     * photos; the full-size embedded preview for RAW) and hand the bytes to the HD decoder. The fast preview
     * stays on screen throughout; [ViewerImage.upgrading]/[ViewerImage.upgradeProgress] drive a small chip.
     */
    private suspend fun loadViewerUpgrade(target: ViewerTarget) {
        val key = target.key
        if (!viewerIsPrimary(key)) return
        // Let quick swipes through the album skip the expensive full-size decode/fetch.
        delay(UPGRADE_DWELL_MS)
        if (!viewerIsPrimary(key)) return
        val local = target.local ?: target.camera?.let { media -> if (target.cameraKey != null) localCopyOf(media) else null }
        if (local != null) {
            upgradeLocalViewer(key, local)
            return
        }
        val media = target.camera ?: run { markViewerSettled(key); return }
        val st = _viewerImages.value[key] ?: return
        if (st.bitmap == null || st.loading || st.settled) return
        updateViewerState(key) { it.copy(upgrading = true, upgradeProgress = 0f) }
        if (!waitTransferIdle { viewerIsPrimary(key) }) {
            updateViewerState(key) { it.copy(upgrading = false, upgradeProgress = null) }
            return
        }
        var lastProgress = -1f
        val full = session.fetchViewerFull(
            media = media,
            onProgress = { p ->
                if (p - lastProgress >= 0.02f || p >= 1f) {
                    lastProgress = p
                    updateViewerState(key) { if (it.upgrading) it.copy(upgradeProgress = p) else it }
                }
            },
            shouldContinue = { viewerIsPrimary(key) },
        )
        if (full == null) {
            if (!viewerIsPrimary(key)) {
                // Superseded by a swipe: leave unsettled so returning to this page tries again.
                updateViewerState(key) { it.copy(upgrading = false, upgradeProgress = null) }
            } else {
                // Keep the sharp preview on screen; stop retrying the original for this page.
                updateViewerState(key) { it.copy(upgrading = false, upgradeProgress = null, settled = true) }
            }
            return
        }
        if (!viewerIsPrimary(key)) {
            updateViewerState(key) { it.copy(upgrading = false, upgradeProgress = null) }
            return
        }
        if (!full.fullResolution) {
            // Only the camera's small fallback thumbnail came back; never replace the sharp preview with it.
            updateViewerState(key) { it.copy(upgrading = false, upgradeProgress = null, settled = true) }
            return
        }
        val bmp = withContext(Dispatchers.Default) { ThumbnailStore.decodeSampled(full.bytes, VIEWER_MAX_DIM, full.exif.orientation) }
        if (bmp == null) {
            updateViewerState(key) { it.copy(upgrading = false, upgradeProgress = null, settled = true) }
            return
        }
        updateViewerState(key) {
            it.copy(
                bitmap = bmp,
                loading = false,
                progress = null,
                error = null,
                exif = full.exif,
                fullResolution = true,
                upgrading = false,
                upgradeProgress = null,
                settled = false,
            )
        }
        if (viewerIsPrimary(key)) decodeAndAttachHdFromBytes(key, full.bytes, full.exif)
        markViewerSettled(key)
    }

    private suspend fun upgradeLocalViewer(key: String, local: LocalMedia) {
        if (local.isVideo) {
            markViewerSettled(key)
            return
        }
        val st = _viewerImages.value[key] ?: return
        val minLong = maxOf(st.bitmap?.width ?: 0, st.bitmap?.height ?: 0)
        val hd = gallery.loadHdImage(local.uri, isRaw = local.isRaw, orientation = st.exif?.orientation ?: 1, minLongSide = minLong)
        if (!viewerStillWants(key)) return
        if (hd != null) updateViewerState(key) { it.copy(hdBitmap = hd) }
        markViewerSettled(key)
    }

    private suspend fun decodeAndAttachHdFromBytes(key: String, bytes: ByteArray, exif: PhotoExif?) {
        val cur = _viewerImages.value[key] ?: return
        val baseLong = maxOf(cur.bitmap?.width ?: 0, cur.bitmap?.height ?: 0)
        if (baseLong <= 0) return
        val hd = withContext(Dispatchers.Default) {
            ThumbnailStore.decodeHighRes(bytes, exif?.orientation ?: 1, minLongSide = baseLong)
        } ?: return
        if (!viewerIsPrimary(key)) return
        updateViewerState(key) { it.copy(hdBitmap = hd) }
    }

    fun openLocalCopyOf(media: CameraMedia) {
        val local = localCopyOf(media)
        if (local == null) {
            toast("本地图库正在刷新，请稍后在「本地」标签查看")
            refreshLocal()
            return
        }
        val list = _localMedia.value
        openLocalViewer(list, list.indexOf(local).coerceAtLeast(0))
    }

    fun openTaskLocal(task: TransferTask) {
        val list = _localMedia.value
        val local = list.firstOrNull { it.id == task.localMediaId || it.uri.toString() == task.localUri }
            ?: localCopyOf(task.media)
        if (local == null) {
            toast("本地文件不存在，正在刷新本地相册")
            refreshLocal()
            return
        }
        openLocalViewer(list, list.indexOf(local).coerceAtLeast(0))
    }

    fun closeViewer() {
        _viewer.value = null
        viewerGateUntilMs = 0L
        viewerPrefetchGateUntilMs = 0L
        viewerWorker?.cancel()
        viewerWorker = null
        synchronized(viewerImageLock) { viewerWanted = emptyList() }
        _viewerImages.update { map ->
            if (map.values.none { it.hdBitmap != null }) map
            else map.mapValues { (_, v) -> if (v.hdBitmap != null) v.copy(hdBitmap = null) else v }
        }
        // Keep the base bitmaps for the closing fade/shared-bounds morph, then release them: a closed viewer
        // used to pin up to three base decodes (tens of MB) for the rest of the process lifetime.
        viewerReleaseJob?.cancel()
        val releaseDelay = (VIEWER_RELEASE_DELAY_MS * maxOf(motionDurationScale(), 1f)).toLong()
        viewerReleaseJob = viewModelScope.launch {
            delay(releaseDelay)
            if (_viewer.value == null) _viewerImages.value = emptyMap()
            viewerReleaseJob = null
        }
    }

    // ---------------------------------------------------------------- settings

    fun openSettings() {
        _showSettings.value = true
    }

    fun closeSettings() {
        _showSettings.value = false
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.themeMode = mode
        _themeMode.value = mode
    }

    fun setLocalTimeline(enabled: Boolean) {
        prefs.localTimeline = enabled
        _localTimeline.value = enabled
    }

    suspend fun clearThumbCache() {
        // Finish cleanup even if the settings sheet is dismissed while the disk wipe is running.
        withContext(NonCancellable) {
            thumbnails.clearMemory()
            withContext(Dispatchers.IO) { thumbnails.clearDisk() }
            _cameraThumbs.value = emptyMap()
            cameraThumbsFailed.value = emptySet()
            _localThumbs.value = emptyMap()
            localThumbsFailed.clear()
            _thumbEpoch.update { it + 1 }
            toast("缩略图缓存已清理")
        }
    }

    suspend fun thumbCacheBytes(): Long = withContext(Dispatchers.IO) { thumbnails.diskSizeBytes() }

    fun toast(message: String) {
        _uiMessages.tryEmit(message)
    }

    fun shareIntentFor(local: LocalMedia) = gallery.shareIntent(local)
    fun viewIntentFor(local: LocalMedia) = gallery.viewIntent(local)
}
