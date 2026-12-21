package com.nikonst.app

import android.app.Application
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.nikonst.app.connection.CameraEndpoint
import com.nikonst.app.connection.CameraSessionManager
import com.nikonst.app.connection.CameraState
import com.nikonst.app.data.AppPreferences
import com.nikonst.app.data.LocalMedia
import com.nikonst.app.data.ThumbnailStore
import com.nikonst.app.discovery.LocalSubnet
import com.nikonst.app.discovery.SubnetMath
import com.nikonst.app.discovery.WifiNetworks
import com.nikonst.app.protocol.AccessMode
import com.nikonst.app.protocol.CameraMedia
import com.nikonst.app.protocol.MediaKind
import com.nikonst.app.protocol.PairingPrompt
import com.nikonst.app.protocol.PhotoExif
import com.nikonst.app.transfer.TransferEngine
import com.nikonst.app.transfer.TransferSnapshot
import com.nikonst.app.transfer.TransferStatus
import com.nikonst.app.transfer.TransferTask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

enum class MainTab { CONNECT, CAMERA, TRANSFER, LOCAL }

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

/** In-app viewer image state for one item; [bitmap] is the sharp decode, [thumb] the cached grid placeholder. */
data class ViewerImage(
    val bitmap: ImageBitmap? = null,
    val thumb: ImageBitmap? = null,
    val loading: Boolean = true,
    val progress: Float? = null,
    val error: String? = null,
    val exif: PhotoExif? = null,
    val fullResolution: Boolean = false,
)

sealed interface ViewerState {
    data class Camera(val state: CameraViewerState) : ViewerState
    data class Local(val state: LocalViewerState) : ViewerState
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as NikonStApp).container
    val session: CameraSessionManager = container.session
    private val transfer: TransferEngine = container.transfer
    private val prefs = container.prefs
    private val gallery = container.gallery
    private val thumbnails = container.thumbnails
    private val discoveryClient = container.discovery

    val sessionState: StateFlow<CameraState> = session.state
    val transferSnapshot: StateFlow<TransferSnapshot> = transfer.snapshot

    val completedIds: StateFlow<Set<String>> = transfer.snapshot
        .map { snap -> snap.tasks.filter { it.status == TransferStatus.COMPLETED }.map { it.id }.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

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

    private val _showManualIp = MutableStateFlow(false)
    val showManualIp: StateFlow<Boolean> = _showManualIp.asStateFlow()
    private val _manualIpError = MutableStateFlow<String?>(null)
    val manualIpError: StateFlow<String?> = _manualIpError.asStateFlow()

    private val _showSettings = MutableStateFlow(false)
    val showSettings: StateFlow<Boolean> = _showSettings.asStateFlow()

    private val _thumbEpoch = MutableStateFlow(0)
    val thumbEpoch: StateFlow<Int> = _thumbEpoch.asStateFlow()

    private val _lastEndpoint = MutableStateFlow<CameraEndpoint?>(prefs.loadLastEndpoint())
    val lastEndpoint: StateFlow<CameraEndpoint?> = _lastEndpoint.asStateFlow()

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val uiMessages: SharedFlow<String> = _uiMessages.asSharedFlow()

    val sessionMessages: SharedFlow<String> get() = session.messages

    private val thumbSemaphore = Semaphore(2)
    private val localSemaphore = Semaphore(3)
    private val thumbLoading: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val localThumbLoading: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private var scanJob: Job? = null
    private var mdnsClose: Closeable? = null
    private val viewerImageLock = Any()
    private var viewerWanted: List<ViewerTarget> = emptyList()
    private var viewerWorker: Job? = null
    private var autoConnectKey: String? = null
    private var pendingNavigateOnConnect = false

    private data class ViewerTarget(
        val key: String,
        val cameraKey: String? = null,
        val camera: CameraMedia? = null,
        val local: LocalMedia? = null,
    )

    companion object {
        private const val VIEWER_MAX_DIM = 2560
        private const val MAX_VIEWER_IMAGES = 3
    }

    init {
        viewModelScope.launch {
            session.state.collect { state ->
                if (state is CameraState.Connected) {
                    cameraThumbsFailed.value = emptySet()
                    _lastEndpoint.value = state.endpoint
                    if (pendingNavigateOnConnect) {
                        pendingNavigateOnConnect = false
                        _tab.value = MainTab.CAMERA
                    }
                    val handles = state.listing.items.map { it.handle }.toSet()
                    _selection.update { sel -> sel.filter { it in handles }.toSet() }
                    val filtered = state.listing.items.size
                    if (filtered == 0 && state.listing.mode == AccessMode.UNKNOWN) {
                        // Nothing to do; UI shows an empty state.
                    }
                } else {
                    _pairingError.value = null
                    if (state !is CameraState.Reconnecting && state !is CameraState.PairingConfirming) {
                        _selection.value = emptySet()
                    }
                }
            }
        }
        viewModelScope.launch {
            var previousDone = emptySet<String>()
            transfer.snapshot.collect { snap ->
                val done = snap.tasks.filter { it.status == TransferStatus.COMPLETED }.map { it.id }.toSet()
                if (done.any { it !in previousDone }) refreshLocal()
                previousDone = done
            }
        }
        viewModelScope.launch {
            transfer.snapshot.collect { snap ->
                if (snap.isTransferring) container.wifiPerfLock.acquire() else container.wifiPerfLock.release()
            }
        }
        refreshLocal()
        startScan(autoConnect = true)
    }

    override fun onCleared() {
        container.wifiPerfLock.release()
        super.onCleared()
    }

    // ---------------------------------------------------------------- navigation

    fun switchTab(target: MainTab) {
        _tab.value = target
        if (target == MainTab.LOCAL) refreshLocal()
    }

    // ---------------------------------------------------------------- discovery

    fun startScan(autoConnect: Boolean = true) {
        val state = session.state.value
        if (state is CameraState.Connected || state is CameraState.Connecting || state.isPairingFlow()) return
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
                    _discovery.update { it.copy(status = "未检测到可用的 Wi-Fi 网络，请先在系统设置中连接相机 Wi-Fi，或手动输入相机 IP") }
                }
                // Camera Wi-Fi AP primary path: dial the camera's Wi-Fi gateway with the real PTP/IP handshake.
                // A bare TCP probe (as subnet scanning does) can hold a Nikon body's single PTP/IP client slot, after
                // which the real InitCommandRequest is ignored and the camera leaves Wi-Fi mode after ~5 seconds.
                val apEndpoint = if (subnets.isNotEmpty()) {
                    runCatching { WifiNetworks.cameraApEndpoint(getApplication()) }.getOrNull()
                } else null
                if (apEndpoint != null && autoConnect) {
                    Log.i("NikonSt", "ap direct ${apEndpoint.host}:${apEndpoint.port} local=${apEndpoint.localAddress ?: "-"}")
                    _discovery.update { it.copy(status = "检测到相机 Wi-Fi，正在直接连接 ${apEndpoint.addressLabel}…") }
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
                        status = if (it.found.isEmpty()) "未发现相机。请确认手机已连接相机 Wi-Fi（相机屏幕显示的 SSID），且相机停留在 Wi-Fi 等待连接画面" else "已发现相机",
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
            _discovery.update { it.copy(found = it.found + endpoint, status = "发现相机 ${endpoint.addressLabel}") }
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
        Log.i("NikonSt", "connectTo ${endpoint.host}:${endpoint.port} local=${endpoint.localAddress ?: "-"} source=${endpoint.source}")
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

    fun openManualIpDialog() {
        _manualIpError.value = null
        _showManualIp.value = true
    }

    fun closeManualIpDialog() {
        _showManualIp.value = false
        _manualIpError.value = null
    }

    fun submitManualIp(hostInput: String, portInput: String) {
        val host = hostInput.trim()
        if (SubnetMath.parseIp(host) == null) {
            _manualIpError.value = "请输入有效的 IPv4 地址，例如 192.168.1.1"
            return
        }
        val port = portInput.trim().toIntOrNull() ?: 15740
        if (port !in 1..65535) {
            _manualIpError.value = "端口应在 1–65535 之间（默认 15740）"
            return
        }
        val local = SubnetMath.localAddressForHost(host, discoveryClient.localSubnets())
        _showManualIp.value = false
        _manualIpError.value = null
        connectTo(CameraEndpoint(host = host, port = port, localAddress = local, source = "manual"))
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
        session.disconnect()
        _tab.value = MainTab.CONNECT
    }

    fun rePair() {
        val state = session.state.value as? CameraState.Connected ?: return
        pendingNavigateOnConnect = true
        viewModelScope.launch {
            session.connect(state.endpoint, manualPairing = true)
        }
    }

    /** Re-opens the last endpoint and probes host pairing before anything else (used from the error card). */
    fun rePairFailed() {
        val ep = session.lastEndpoint ?: _lastEndpoint.value ?: return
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
        viewModelScope.launch { session.refreshMedia() }
    }

    // ---------------------------------------------------------------- thumbnails

    fun thumbKey(cameraKey: String, media: CameraMedia): String = "$cameraKey|${media.handle}|${media.size}"

    fun requestThumb(media: CameraMedia) {
        val connected = session.state.value as? CameraState.Connected ?: return
        val key = thumbKey(connected.cameraKey, media)
        if (_cameraThumbs.value.containsKey(key) || cameraThumbsFailed.value.contains(key)) return
        thumbnails.getThumb(key)?.let { bmp ->
            putCameraThumb(key, bmp)
            return
        }
        if (!thumbLoading.add(key)) return
        viewModelScope.launch {
            try {
                val bmp = thumbSemaphore.withPermit {
                    while (isActive && transfer.snapshot.value.isTransferring) delay(300)
                    // The camera's 640px large thumbnail has no EXIF; orientation comes from the original's header.
                    thumbnails.loadCameraThumb(
                        key = key,
                        orientationFetcher = { session.fetchOrientation(media) },
                        fetcher = { session.fetchThumbnail(media) },
                    )
                }
                if (bmp != null) {
                    putCameraThumb(key, bmp)
                } else {
                    cameraThumbsFailed.update { it + key }
                }
            } finally {
                thumbLoading.remove(key)
            }
        }
    }

    fun requestLocalThumb(local: LocalMedia) {
        if (_localThumbs.value.containsKey(local.id)) return
        thumbnails.getLocal("localthumb|${local.id}")?.let { bmp ->
            putLocalThumb(local.id, bmp)
            return
        }
        if (!localThumbLoading.add(local.id)) return
        viewModelScope.launch {
            try {
                val bmp = localSemaphore.withPermit { gallery.loadThumbnail(local.uri, 360) }
                if (bmp != null) {
                    thumbnails.putLocalThumb("localthumb|${local.id}", bmp)
                    putLocalThumb(local.id, bmp)
                }
            } finally {
                localThumbLoading.remove(local.id)
            }
        }
    }

    private fun putCameraThumb(key: String, bitmap: ImageBitmap) {
        _cameraThumbs.update { old -> boundedMap(old, key, bitmap, 60) }
    }

    private fun putLocalThumb(id: Long, bitmap: ImageBitmap) {
        _localThumbs.update { old -> boundedMap(old, id, bitmap, 60) }
    }

    private fun <K, V> boundedMap(old: Map<K, V>, key: K, value: V, limit: Int): Map<K, V> {
        val map = LinkedHashMap<K, V>(old)
        map.remove(key)
        map[key] = value
        val iterator = map.entries.iterator()
        while (map.size > limit && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
        return map
    }

    // ---------------------------------------------------------------- selection & downloads

    fun setFilter(filter: MediaFilter) {
        _mediaFilter.value = filter
        _selection.value = emptySet()
    }

    fun toggleSelect(media: CameraMedia) {
        _selection.update { if (media.handle in it) it - media.handle else it + media.handle }
    }

    fun clearSelection() {
        _selection.value = emptySet()
    }

    fun selectAll(visible: List<CameraMedia>) {
        _selection.value = visible.map { it.handle }.toSet()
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
        val added = transfer.enqueue(listOf(media), connected.cameraKey)
        if (added > 0) toast("已加入传输队列：${media.fileName}") else toast("已在队列或已下载：${media.fileName}")
    }

    private fun enqueueAndOpen(items: List<CameraMedia>, cameraKey: String) {
        val fresh = items.filterNot { isDownloaded(cameraKey, it) }
        val skipped = items.size - fresh.size
        _selection.value = emptySet()
        if (fresh.isEmpty()) {
            toast("所选照片均已下载，无需重复下载")
            return
        }
        val added = transfer.enqueue(fresh, cameraKey)
        if (added > 0) {
            _tab.value = MainTab.TRANSFER
            if (skipped > 0) toast("已跳过 $skipped 个已下载文件")
        } else {
            toast("所选照片已在队列或已下载")
        }
    }

    fun retryTask(id: String) = transfer.retry(id)
    fun cancelTask(id: String) = transfer.cancel(id)
    fun removeTask(id: String) = transfer.remove(id)
    fun retryAllFailed() {
        transfer.retryAllFailed()
    }
    fun clearFinishedTasks() {
        transfer.clearFinished()
        _tab.value = MainTab.TRANSFER
    }

    fun isDownloaded(cameraKey: String, media: CameraMedia): Boolean {
        if (TransferEngine.taskId(cameraKey, media) in completedIds.value) return true
        return localCopyOf(media) != null
    }

    fun localCopyOf(media: CameraMedia): LocalMedia? = _localMedia.value.firstOrNull { matchesMedia(it, media) }

    fun matchesMedia(local: LocalMedia, media: CameraMedia): Boolean {
        if (local.size != media.size) return false
        val dot = media.fileName.lastIndexOf('.')
        val base = if (dot > 0) media.fileName.substring(0, dot) else media.fileName
        val ext = if (dot > 0) media.fileName.substring(dot) else ""
        val name = local.displayName
        return name == media.fileName || name == "$base (1)$ext" || (name.startsWith("$base (") && name.endsWith(")" + ext))
    }

    // ---------------------------------------------------------------- local gallery

    fun refreshLocal() {
        viewModelScope.launch {
            _localLoading.value = true
            try {
                val list = gallery.query()
                _localMedia.value = list
                _localThumbs.update { thumbs -> thumbs.filterKeys { id -> list.any { it.id == id } } }
            } finally {
                _localLoading.value = false
            }
        }
    }

    fun deleteLocal(local: LocalMedia) {
        viewModelScope.launch {
            val ok = gallery.delete(local)
            if (ok) {
                toast("已删除本地文件：${local.displayName}")
                refreshLocal()
                val cur = _viewer.value
                if (cur is ViewerState.Local && cur.state.current.id == local.id) _viewer.value = null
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
        _viewer.value = ViewerState.Camera(state)
        focusCameraViewer(state.cameraKey, items, state.index)
    }

    fun openLocalViewer(items: List<LocalMedia>, index: Int) {
        if (items.isEmpty()) return
        val state = LocalViewerState(items = items, index = index.coerceIn(0, items.lastIndex))
        _viewer.value = ViewerState.Local(state)
        focusLocalViewer(items, state.index)
    }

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
                if (cur.state.index != index) _viewer.value = ViewerState.Local(cur.state.copy(index = index))
                focusLocalViewer(cur.state.items, index)
            }
            null -> Unit
        }
    }

    fun retryViewerImage(key: String) {
        val cur = _viewer.value ?: return
        _viewerImages.update { map ->
            val old = map[key] ?: return@update map
            map + (key to old.copy(loading = true, progress = null, error = null))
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
        synchronized(viewerImageLock) {
            viewerWanted = wanted
            // Seed placeholders with whatever thumbnails the grids already hold.
            for (t in wanted) {
                if (_viewerImages.value[t.key] == null) {
                    val thumb = when {
                        t.local != null -> _localThumbs.value[t.local.id] ?: thumbnails.getLocal("localthumb|${t.local.id}")
                        t.cameraKey != null && t.camera != null -> {
                            val tk = thumbKey(t.cameraKey, t.camera)
                            _cameraThumbs.value[tk] ?: thumbnails.getThumb(tk)
                        }
                        else -> null
                    }
                    putViewerImage(t.key, ViewerImage(thumb = thumb, loading = true))
                }
            }
            if (viewerWorker?.isActive != true) {
                viewerWorker = viewModelScope.launch { drainViewerQueue() }
            }
        }
    }

    private suspend fun drainViewerQueue() {
        try {
            while (currentCoroutineContext().isActive && _viewer.value != null) {
                val next = synchronized(viewerImageLock) {
                    val transferring = transfer.snapshot.value.isTransferring
                    val candidate = viewerWanted.withIndex().firstOrNull { (i, t) ->
                        (i == 0 || !transferring) && run {
                            val st = _viewerImages.value[t.key]
                            st == null || st.loading
                        }
                    }?.value
                    if (candidate == null) viewerWorker = null
                    candidate
                } ?: break
                if (_viewerImages.value[next.key] == null) putViewerImage(next.key, ViewerImage(loading = true))
                loadViewerTarget(next)
            }
        } finally {
            val job = currentCoroutineContext()[Job]
            synchronized(viewerImageLock) { if (viewerWorker === job) viewerWorker = null }
        }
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

    private suspend fun loadViewerTarget(target: ViewerTarget) {
        try {
            val local = target.local
            if (local != null) {
                val res = gallery.loadFullImage(local.uri, isRaw = local.isRaw, isVideo = local.isVideo, maxDim = VIEWER_MAX_DIM)
                val thumb = _viewerImages.value[target.key]?.thumb
                if (res != null) {
                    putViewerImage(
                        target.key,
                        ViewerImage(bitmap = res.bitmap, thumb = thumb, loading = false, exif = res.exif, fullResolution = !local.isRaw && !local.isVideo),
                    )
                } else {
                    putViewerImage(target.key, ViewerImage(thumb = thumb, loading = false, error = "无法读取该文件"))
                }
                return
            }
            val media = target.camera ?: return
            val cameraKey = target.cameraKey
            // Prefer an already-downloaded local copy: instant, full resolution and no extra Wi-Fi traffic.
            val localCopy = if (cameraKey != null) localCopyOf(media) else null
            if (localCopy != null) {
                val res = gallery.loadFullImage(localCopy.uri, isRaw = localCopy.isRaw, isVideo = localCopy.isVideo, maxDim = VIEWER_MAX_DIM)
                if (res != null) {
                    val thumb = _viewerImages.value[target.key]?.thumb
                    putViewerImage(
                        target.key,
                        ViewerImage(bitmap = res.bitmap, thumb = thumb, loading = false, exif = res.exif, fullResolution = !localCopy.isRaw && !localCopy.isVideo),
                    )
                    return
                }
            }
            while (currentCoroutineContext().isActive && transfer.snapshot.value.isTransferring) delay(250)
            val data = session.fetchViewerImage(media) { progress ->
                val cur = _viewerImages.value[target.key] ?: ViewerImage(loading = true)
                if (cur.loading) putViewerImage(target.key, cur.copy(progress = progress))
            }
            val cur = _viewerImages.value[target.key] ?: ViewerImage(loading = true)
            if (data == null) {
                putViewerImage(target.key, cur.copy(loading = false, error = "无法加载高清预览"))
                return
            }
            val bmp = withContext(Dispatchers.Default) {
                ThumbnailStore.decodeSampled(data.bytes, VIEWER_MAX_DIM, data.exif.orientation)
            }
            if (bmp != null) {
                putViewerImage(
                    target.key,
                    ViewerImage(bitmap = bmp, thumb = cur.thumb, loading = false, exif = data.exif, fullResolution = data.fullResolution),
                )
            } else {
                putViewerImage(target.key, cur.copy(loading = false, error = "无法解码该图片"))
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val cur = _viewerImages.value[target.key] ?: ViewerImage(loading = true)
            putViewerImage(target.key, cur.copy(loading = false, error = e.message ?: "加载失败"))
        }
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
        synchronized(viewerImageLock) { viewerWanted = emptyList() }
    }

    // ---------------------------------------------------------------- settings

    fun openSettings() {
        _showSettings.value = true
    }

    fun closeSettings() {
        _showSettings.value = false
    }

    fun updateHostName(name: String) {
        prefs.hostName = name
        toast("本机名称已保存，将在下次连接时生效")
    }

    fun hostName(): String = prefs.hostName
    fun hostGuidHex(): String = AppPreferences.bytesToHex(prefs.hostGuid())

    fun resetHostIdentity() {
        prefs.resetHostIdentity()
        closeViewer()
        _viewerImages.value = emptyMap()
        session.disconnect()
        pendingNavigateOnConnect = false
        _tab.value = MainTab.CONNECT
        _showSettings.value = false
        toast("已重置配对身份，请重新搜索连接相机")
    }

    fun clearThumbCache() {
        thumbnails.clearMemory()
        thumbnails.clearDisk()
        _cameraThumbs.value = emptyMap()
        cameraThumbsFailed.value = emptySet()
        _localThumbs.value = emptyMap()
        _thumbEpoch.update { it + 1 }
        toast("缩略图缓存已清理")
    }

    fun thumbCacheBytes(): Long = thumbnails.diskSizeBytes()

    fun toast(message: String) {
        _uiMessages.tryEmit(message)
    }

    fun shareIntentFor(local: LocalMedia) = gallery.shareIntent(local)
    fun viewIntentFor(local: LocalMedia) = gallery.viewIntent(local)
}
