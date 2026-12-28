package com.seagazer.nikz.remote

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import com.seagazer.nikz.connection.CameraSessionManager
import com.seagazer.nikz.connection.CameraState
import com.seagazer.nikz.data.ThumbnailStore
import com.seagazer.nikz.protocol.LiveViewFrame
import com.seagazer.nikz.protocol.NormalizedRect
import com.seagazer.nikz.protocol.PtpRc
import com.seagazer.nikz.protocol.RemoteOpResult
import com.seagazer.nikz.protocol.RemotePropertyState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class RemotePhase { IDLE, STARTING, LIVE, ERROR }

/**
 * UI state of the remote-control module. [properties] mirror the camera's DevicePropDesc values;
 * [focusPoint] is the normalized tap position shown as the AF box until the frame header reports the
 * camera's own focus point, which [cameraAfArea] carries (normalized to the displayed image content).
 * Live-view frames are published separately through [liveViewFrameFlow] so a 10 fps frame stream does not
 * recompose the whole remote screen (dials, shutter row, properties) on every frame.
 */
data class RemoteUiState(
    val phase: RemotePhase = RemotePhase.IDLE,
    val message: String? = null,
    val properties: List<RemotePropertyState> = emptyList(),
    val propertiesLoading: Boolean = false,
    val propertiesLoaded: Boolean = false,
    val capturing: Boolean = false,
    val focusing: Boolean = false,
    val movieBusy: Boolean = false,
    val recording: Boolean = false,
    val busyProperty: Int? = null,
    val shutterAutoFocus: Boolean = true,
    val selfTimerSeconds: Int = 0,
    val countdown: Int? = null,
    val focusPoint: Offset? = null,
    val cameraAfArea: NormalizedRect? = null,
) {
    val liveViewActive: Boolean get() = phase == RemotePhase.STARTING || phase == RemotePhase.LIVE
}

/**
 * Orchestrates the remote-control tab: live view start/stop and frame polling, exposure property
 * read/write, tap-to-focus, shutter (with optional self-timer) and movie recording. All camera I/O goes
 * through [CameraSessionManager]; frame decoding happens on [Dispatchers.Default]; state is mutated on the
 * scope's dispatcher (main). A generation counter makes stale jobs from a previous live-view session inert.
 */
class RemoteControlManager(
    private val scope: CoroutineScope,
    private val session: CameraSessionManager,
    private val isTransferBusy: () -> Boolean,
    private val onCaptured: () -> Unit,
    private val onToast: (String) -> Unit,
) {
    companion object {
        private const val FRAME_INTERVAL_MS = 90L
        private const val FRAME_EMPTY_DELAY_MS = 120L
        private const val FRAME_BUSY_DELAY_MS = 180L
        private const val MAX_FRAME_FAILURES = 25
        private const val MAX_NOT_LIVE_FAILURES = 6
        private const val CAPTURE_SETTLE_MS = 700L
        private const val CAPTURE_GUARD_MS = 1_200L
    }

    private val _state = MutableStateFlow(RemoteUiState())
    val state: StateFlow<RemoteUiState> = _state.asStateFlow()

    private val _frame = MutableStateFlow<ImageBitmap?>(null)
    /** Latest decoded live-view frame; kept out of [state] so frame updates only recompose the viewfinder image. */
    val frame: StateFlow<ImageBitmap?> = _frame.asStateFlow()

    @Volatile private var entered = false
    @Volatile private var generation = 0L
    @Volatile private var captureGuardUntil = 0L
    @Volatile private var lastFrameDomain: LiveViewFrame? = null
    // Serializes compound camera operations (write + property reload, AF, capture, movie, refreshes) so a
    // capture/AF requested while a parameter write is still running queues behind it instead of colliding.
    private val opLock = Mutex()
    private var liveJob: Job? = null
    private var propsJob: Job? = null
    private var shutterJob: Job? = null
    private var shutdownJob: Job? = null
    private var capturedSinceOpen = false

    // ---------------------------------------------------------------- lifecycle

    /** Called when the remote tab becomes visible. Idempotent while live view is running or starting. */
    fun enter() {
        if (session.state.value !is CameraState.Connected) return
        val cur = _state.value
        if (entered && (cur.phase == RemotePhase.STARTING || cur.phase == RemotePhase.LIVE)) return
        if (isTransferBusy()) {
            _frame.value = null
            _state.update {
                it.copy(
                    phase = RemotePhase.IDLE,
                    message = "传输进行中：请先在「传输」页暂停或等待完成后再使用遥控拍摄",
                    capturing = false,
                    focusing = false,
                    movieBusy = false,
                    countdown = null,
                    busyProperty = null,
                )
            }
            return
        }
        entered = true
        val gen = ++generation
        lastFrameDomain = null
        liveJob?.cancel()
        _frame.value = null
        _state.update {
            it.copy(
                phase = RemotePhase.STARTING,
                message = "正在开启实时取景…",
                properties = emptyList(),
                propertiesLoading = false,
                propertiesLoaded = false,
                capturing = false,
                focusing = false,
                movieBusy = false,
                recording = false,
                busyProperty = null,
                countdown = null,
                focusPoint = null,
                cameraAfArea = null,
            )
        }
        liveJob = scope.launch { runLiveView(gen) }
    }

    /** User pressed "开启实时取景" / "重试" (or an error state wants to restart). */
    fun restartLiveView() = enter()

    /** Leaves the remote tab: stops live view, cancels timers and refreshes the gallery if a photo was taken. */
    fun leave() {
        val prev = _state.value
        val wasActive = entered || prev.phase != RemotePhase.IDLE || _frame.value != null
        val wasRecording = prev.recording
        val wasCapturing = prev.capturing
        entered = false
        generation++
        val frameJob = liveJob
        liveJob = null
        propsJob?.cancel(); propsJob = null
        shutterJob?.cancel(); shutterJob = null
        frameJob?.cancel()
        val previousShutdown = shutdownJob
        _frame.value = null
        _state.value = RemoteUiState(
            shutterAutoFocus = prev.shutterAutoFocus,
            selfTimerSeconds = prev.selfTimerSeconds,
        )
        if (!wasActive && !wasRecording) return
        val hadCapture = capturedSinceOpen && !wasCapturing
        if (!wasCapturing) capturedSinceOpen = false
        shutdownJob = scope.launch {
            previousShutdown?.join()
            frameJob?.join()
            if (wasRecording) withContext(NonCancellable) { runCatching { session.remoteStopMovie() } }
            if (session.isConnected()) withContext(NonCancellable) { runCatching { session.remoteStopLiveView() } }
            if (hadCapture) onCaptured()
        }
    }

    /** Session is no longer connected (disconnect, link lost, reconnect in progress): drop state without I/O. */
    fun abort() {
        entered = false
        generation++
        val frameJob = liveJob
        liveJob = null
        propsJob?.cancel(); propsJob = null
        shutterJob?.cancel(); shutterJob = null
        frameJob?.cancel()
        shutdownJob = null
        capturedSinceOpen = false
        _frame.value = null
        _state.update {
            it.copy(
                phase = RemotePhase.IDLE,
                message = null,
                properties = emptyList(),
                propertiesLoading = false,
                propertiesLoaded = false,
                capturing = false,
                focusing = false,
                movieBusy = false,
                recording = false,
                busyProperty = null,
                countdown = null,
                focusPoint = null,
                cameraAfArea = null,
            )
        }
    }

    // ---------------------------------------------------------------- live view loop

    private suspend fun runLiveView(gen: Long) {
        try {
            shutdownJob?.join()
            if (gen != generation || !entered) return
            val start = session.remoteStartLiveView()
            if (!start.ok) {
                if (gen == generation && entered) {
                    _state.update { it.copy(phase = RemotePhase.ERROR, message = start.message ?: "无法开启实时取景") }
                }
                return
            }
            if (gen != generation || !entered) {
                withContext(NonCancellable) { session.remoteStopLiveView() }
                return
            }
            _state.update { it.copy(phase = RemotePhase.LIVE, message = null) }
            launchPropertiesRefresh(gen)
            var failures = 0
            while (currentCoroutineContext().isActive && gen == generation && entered) {
                val cur = _state.value
                if (cur.capturing || cur.focusing || cur.movieBusy || cur.busyProperty != null ||
                    System.currentTimeMillis() < captureGuardUntil
                ) {
                    delay(60)
                    continue
                }
                val res = session.remoteLiveViewFrame()
                if (res.frame != null) {
                    failures = 0
                    lastFrameDomain = res.frame
                    val cameraAf = res.frame.cameraAfArea
                    val bmp = withContext(Dispatchers.Default) {
                        // Power-of-two sampling only: no second createScaledBitmap copy per frame.
                        ThumbnailStore.decodeLiveFrame(res.frame.jpeg)
                    }
                    if (bmp != null && gen == generation && entered) {
                        _frame.value = bmp
                    }
                    // Mirror the camera's own AF point from the frame header so the drawn box follows the
                    // camera (nearest AF grid point / subject detection) instead of the raw tap position.
                    if (cameraAf != null && gen == generation && entered && _state.value.cameraAfArea != cameraAf) {
                        _state.update { it.copy(cameraAfArea = cameraAf) }
                    }
                    delay(FRAME_INTERVAL_MS)
                } else if (res.code == PtpRc.OK) {
                    delay(FRAME_EMPTY_DELAY_MS)
                } else if (isRetryableFrameCode(res.code)) {
                    failures++
                    val limit = if (res.code == PtpRc.NIKON_NOT_LIVE_VIEW) MAX_NOT_LIVE_FAILURES else MAX_FRAME_FAILURES
                    if (failures >= limit) {
                        failLiveView(gen, res.message ?: "实时取景中断")
                        return
                    }
                    delay(FRAME_BUSY_DELAY_MS)
                } else {
                    failLiveView(gen, res.message ?: "实时取景中断（0x%04X）".format(res.code))
                    return
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (gen == generation && entered) failLiveView(gen, e.message ?: "实时取景中断")
        }
    }

    private fun isRetryableFrameCode(code: Int): Boolean =
        code == PtpRc.DEVICE_BUSY || code == PtpRc.NIKON_INVALID_STATUS ||
            code == PtpRc.NIKON_NOT_LIVE_VIEW || code == PtpRc.GENERAL_ERROR

    private suspend fun failLiveView(gen: Long, message: String) {
        if (gen != generation || !entered) return
        entered = false
        _state.update {
            it.copy(
                phase = RemotePhase.ERROR,
                message = message,
                capturing = false,
                focusing = false,
                movieBusy = false,
                busyProperty = null,
                countdown = null,
            )
        }
        withContext(NonCancellable) { runCatching { session.remoteStopLiveView() } }
    }

    // ---------------------------------------------------------------- exposure properties

    fun refreshProperties() {
        if (_state.value.phase != RemotePhase.LIVE) return
        launchPropertiesRefresh(generation)
    }

    private fun launchPropertiesRefresh(gen: Long) {
        propsJob?.cancel()
        _state.update { it.copy(propertiesLoading = true) }
        propsJob = scope.launch {
            val props = try {
                opLock.withLock { session.remoteProperties() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (gen != generation || !entered) return@launch
            _state.update {
                if (props == null) it.copy(propertiesLoading = false, propertiesLoaded = true)
                else it.copy(properties = props, propertiesLoading = false, propertiesLoaded = true)
            }
        }
    }

    fun setProperty(code: Int, value: Long) {
        val cur = _state.value
        if (cur.phase != RemotePhase.LIVE || cur.busyProperty != null || cur.capturing) return
        val gen = generation
        _state.update { it.copy(busyProperty = code) }
        scope.launch {
            // Write + full reload form one critical section: changing the shooting mode changes which
            // properties are writable, and the reload must not interleave with a queued AF/capture.
            val (result, props) = opLock.withLock {
                val res = try {
                    session.remoteSetProperty(code, value)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    RemoteOpResult(false, message = e.message ?: "设置失败")
                }
                // Reload regardless of success so a rejected write rolls the dials back.
                val reloaded = try {
                    session.remoteProperties()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                res to reloaded
            }
            if (gen != generation || !entered) return@launch
            if (!result.ok) onToast(result.message ?: "设置失败")
            _state.update {
                it.copy(
                    busyProperty = null,
                    properties = props ?: it.properties,
                    propertiesLoaded = true,
                )
            }
        }
    }

    // ---------------------------------------------------------------- focus / shutter / movie

    fun tapFocus(normalizedX: Float, normalizedY: Float) {
        val cur = _state.value
        if (cur.phase != RemotePhase.LIVE || cur.focusing || cur.capturing) return
        val gen = generation
        val nx = normalizedX.coerceIn(0f, 1f)
        val ny = normalizedY.coerceIn(0f, 1f)
        _state.update { it.copy(focusing = true, focusPoint = Offset(nx, ny), cameraAfArea = null) }
        scope.launch {
            val result = try {
                opLock.withLock { session.remoteTouchFocus(nx, ny, lastFrameDomain) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RemoteOpResult(false, message = e.message ?: "移动对焦点失败")
            }
            if (gen != generation || !entered) return@launch
            _state.update { it.copy(focusing = false) }
            if (!result.ok) onToast(result.message ?: "移动对焦点失败")
        }
    }

    fun afDrive() {
        val cur = _state.value
        if (cur.phase != RemotePhase.LIVE || cur.focusing || cur.capturing) return
        val gen = generation
        _state.update { it.copy(focusing = true) }
        scope.launch {
            val result = try {
                opLock.withLock { session.remoteAfDrive() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RemoteOpResult(false, message = e.message ?: "自动对焦失败")
            }
            if (gen != generation || !entered) return@launch
            _state.update { it.copy(focusing = false) }
            if (!result.ok) onToast(result.message ?: "自动对焦失败")
        }
    }

    fun capture() {
        val cur = _state.value
        if (cur.phase != RemotePhase.LIVE || cur.capturing || cur.countdown != null) return
        val gen = generation
        if (cur.selfTimerSeconds > 0) {
            shutterJob?.cancel()
            shutterJob = scope.launch {
                for (n in cur.selfTimerSeconds downTo 1) {
                    if (gen != generation || !entered) return@launch
                    _state.update { it.copy(countdown = n) }
                    delay(1_000)
                }
                if (gen != generation || !entered) return@launch
                _state.update { it.copy(countdown = null) }
                doCapture(gen)
            }
        } else {
            scope.launch { doCapture(gen) }
        }
    }

    private suspend fun doCapture(gen: Long) {
        if (gen != generation || !entered || _state.value.capturing) return
        captureGuardUntil = System.currentTimeMillis() + 4_000
        _state.update { it.copy(capturing = true, countdown = null) }
        val autofocus = _state.value.shutterAutoFocus
        val result = try {
            opLock.withLock { session.remoteCapture(autofocus) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            RemoteOpResult(false, message = e.message ?: "拍摄失败")
        }
        if (result.ok) {
            capturedSinceOpen = true
            if (gen == generation && entered) {
                onToast("已拍摄")
                delay(CAPTURE_SETTLE_MS)
            } else {
                // Finished after leaving the remote tab: refresh the camera gallery once the file is written.
                capturedSinceOpen = false
                scope.launch {
                    delay(1_500)
                    if (session.isConnected()) onCaptured()
                }
            }
        } else if (gen == generation && entered) {
            onToast(result.message ?: "拍摄失败")
        }
        captureGuardUntil = System.currentTimeMillis() + CAPTURE_GUARD_MS
        if (gen == generation && entered) _state.update { it.copy(capturing = false) }
    }

    fun toggleRecording() {
        val cur = _state.value
        if (cur.phase != RemotePhase.LIVE || cur.capturing || cur.movieBusy) return
        val gen = generation
        val start = !cur.recording
        _state.update { it.copy(movieBusy = true) }
        scope.launch {
            val result = try {
                opLock.withLock {
                    if (start) session.remoteStartMovie() else session.remoteStopMovie()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RemoteOpResult(false, message = e.message ?: "录制操作失败")
            }
            if (gen != generation || !entered) return@launch
            _state.update {
                it.copy(
                    movieBusy = false,
                    recording = if (result.ok) start else it.recording,
                )
            }
            if (result.ok) {
                onToast(if (start) "开始录制" else "已停止录制")
            } else {
                val hint = if (start) "（部分机型需在相机上切到视频模式后再试）" else ""
                onToast((result.message ?: "录制操作失败") + hint)
            }
        }
    }

    fun toggleAutoFocus() {
        _state.update { it.copy(shutterAutoFocus = !it.shutterAutoFocus) }
    }

    fun cycleSelfTimer() {
        if (_state.value.countdown != null) return
        _state.update {
            val next = when (it.selfTimerSeconds) {
                0 -> 2
                2 -> 5
                5 -> 10
                else -> 0
            }
            it.copy(selfTimerSeconds = next)
        }
    }
}
