package com.seagazer.nikz.usb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.app.PendingIntent
import androidx.core.content.ContextCompat
import com.seagazer.nikz.connection.CameraEndpoint
import com.seagazer.nikz.connection.CameraLink
import com.seagazer.nikz.protocol.PtpLinkException
import com.seagazer.nikz.protocol.PtpUsbPipe
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/** A USB device that exposes a PTP (still-image bulk) interface. */
data class UsbCameraDevice(
    val deviceId: Int,
    val vendorId: Int,
    val productId: Int,
    val deviceName: String,
    val productName: String?,
    val displayName: String,
    val hasPermission: Boolean,
    val isNikon: Boolean,
)

sealed interface UsbCameraEvent {
    data class Attached(val deviceId: Int) : UsbCameraEvent
    data class Detached(val deviceId: Int) : UsbCameraEvent
}

interface UsbCameraAccess {
    val cameras: StateFlow<List<UsbCameraDevice>>
    val events: SharedFlow<UsbCameraEvent>

    /** Requests the system USB permission dialog; [onResult] runs on the main thread. */
    fun requestPermission(deviceId: Int, onResult: (Boolean) -> Unit)

    /** Opens the device's PTP interface and returns a bulk pipe for [com.seagazer.nikz.protocol.PtpUsbConnection]. */
    fun openPipe(endpoint: CameraEndpoint): PtpUsbPipe

    /** Builds the USB [CameraEndpoint] for the session manager (includes the serial when readable). */
    fun endpointFor(device: UsbCameraDevice): CameraEndpoint
}

/**
 * Detects Nikon / PTP-USB cameras attached to the phone's USB-C port (USB Host), handles per-device
 * permission via [UsbManager.requestPermission] and hot-plug broadcasts, and opens bulk pipes.
 */
class UsbCameraManager(context: Context) : UsbCameraAccess {
    companion object {
        const val NIKON_VENDOR_ID = 0x04B0
        private const val STILL_IMAGE_SUBCLASS = 1
        private const val STILL_IMAGE_PROTOCOL_PTP = 1
        private const val PERMISSION_TIMEOUT_MS = 60_000L
        private const val ACTION_USB_PERMISSION = "com.seagazer.nikz.USB_PERMISSION"
        private const val EXTRA_DEVICE_ID = "com.seagazer.nikz.extra.DEVICE_ID"
        private const val LOG_TAG = "NikonSt"
    }

    private val appContext = context.applicationContext
    private val usbManager: UsbManager? = appContext.getSystemService(Context.USB_SERVICE) as? UsbManager

    private val _cameras = MutableStateFlow<List<UsbCameraDevice>>(emptyList())
    override val cameras: StateFlow<List<UsbCameraDevice>> = _cameras.asStateFlow()

    private val _events = MutableSharedFlow<UsbCameraEvent>(extraBufferCapacity = 8)
    override val events: SharedFlow<UsbCameraEvent> = _events.asSharedFlow()

    private val pendingPermissions = ConcurrentHashMap<Int, (Boolean) -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())

    private data class PtpInterface(val usbInterface: UsbInterface, val out: UsbEndpoint, val inEndpoint: UsbEndpoint)

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    @Suppress("DEPRECATION")
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val deviceId = device?.deviceId ?: intent.getIntExtra(EXTRA_DEVICE_ID, -1)
                    refresh()
                    val callback = pendingPermissions.remove(deviceId)
                    log("usb permission device=$deviceId granted=$granted")
                    callback?.invoke(granted)
                }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    @Suppress("DEPRECATION")
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    refresh()
                    if (device != null) {
                        log("usb attached ${device.deviceName} vid=0x%04X pid=0x%04X".format(device.vendorId, device.productId))
                        _events.tryEmit(UsbCameraEvent.Attached(device.deviceId))
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    @Suppress("DEPRECATION")
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    refresh()
                    if (device != null) {
                        // Never leave a pending authorization callback/UI stuck when the device disappears.
                        val pending = pendingPermissions.remove(device.deviceId)
                        log("usb detached ${device.deviceName} vid=0x%04X pid=0x%04X".format(device.vendorId, device.productId))
                        if (pending != null) pending(false)
                        _events.tryEmit(UsbCameraEvent.Detached(device.deviceId))
                    }
                }
            }
        }
    }

    init {
        try {
            val filter = IntentFilter().apply {
                addAction(ACTION_USB_PERMISSION)
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        } catch (e: Exception) {
            log("usb receiver register failed: ${e.message}")
        }
        // The initial device enumeration is a binder call with permission checks; AppContainer runs it on IO
        // so launch does not block the main thread on USB probing.
    }

    /** Re-reads [UsbManager.getDeviceList] and publishes the PTP-capable cameras. */
    fun refresh() {
        val manager = usbManager
        if (manager == null) {
            _cameras.value = emptyList()
            return
        }
        val list = runCatching { manager.deviceList.values }.getOrDefault(emptyList())
            .mapNotNull { device ->
                val ptp = findPtpInterface(device) ?: return@mapNotNull null
                val name = device.productName?.trim()?.takeIf { it.isNotBlank() }
                val nikon = device.vendorId == NIKON_VENDOR_ID
                UsbCameraDevice(
                    deviceId = device.deviceId,
                    vendorId = device.vendorId,
                    productId = device.productId,
                    deviceName = device.deviceName,
                    productName = name,
                    displayName = name ?: if (nikon) "Nikon 相机（USB）" else "USB 相机",
                    hasPermission = runCatching { manager.hasPermission(device) }.getOrDefault(false),
                    isNikon = nikon,
                )
            }
            .sortedWith(compareByDescending<UsbCameraDevice> { it.isNikon }.thenBy { it.deviceId })
        _cameras.value = list
    }

    override fun requestPermission(deviceId: Int, onResult: (Boolean) -> Unit) {
        val manager = usbManager
        if (manager == null) {
            onResult(false)
            return
        }
        val device = runCatching { manager.deviceList.values.firstOrNull { it.deviceId == deviceId } }.getOrNull()
        if (device == null) {
            refresh()
            onResult(false)
            return
        }
        if (runCatching { manager.hasPermission(device) }.getOrDefault(false)) {
            refresh()
            onResult(true)
            return
        }
        val callback: (Boolean) -> Unit = onResult
        pendingPermissions[deviceId] = callback
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(appContext.packageName).putExtra(EXTRA_DEVICE_ID, deviceId)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
        val pendingIntent = PendingIntent.getBroadcast(appContext, deviceId, intent, flags)
        try {
            manager.requestPermission(device, pendingIntent)
            log("usb permission requested device=$deviceId")
            // Safety net: if the result broadcast never arrives (dialog killed / ROM quirk), unblock the UI.
            mainHandler.postDelayed({
                if (pendingPermissions.remove(deviceId, callback)) {
                    log("usb permission timeout device=$deviceId")
                    callback(false)
                }
            }, PERMISSION_TIMEOUT_MS)
        } catch (e: Exception) {
            pendingPermissions.remove(deviceId, callback)
            log("usb permission request failed: ${e.message}")
            callback(false)
        }
    }

    override fun openPipe(endpoint: CameraEndpoint): PtpUsbPipe {
        val manager = usbManager ?: throw PtpLinkException("这台手机不支持 USB Host，无法使用 USB 连接相机")
        val deviceId = endpoint.usbDeviceId ?: throw PtpLinkException("USB 相机信息缺失，请重新插入数据线")
        val device = runCatching { manager.deviceList.values.firstOrNull { it.deviceId == deviceId } }.getOrNull()
            ?: throw PtpLinkException("USB 相机已断开，请重新连接数据线后重试")
        if (endpoint.usbVendorId != null && device.vendorId != endpoint.usbVendorId) {
            throw PtpLinkException("USB 设备已更换，请重新插入数据线并点击「USB 连接相机」")
        }
        if (!runCatching { manager.hasPermission(device) }.getOrDefault(false)) {
            throw PtpLinkException("未获得 USB 访问授权，请重新点击「USB 连接相机」并在弹窗中允许")
        }
        val ptp = findPtpInterface(device)
            ?: throw PtpLinkException("已连接的 USB 设备不是 PTP 相机（未找到批量读写端点）")
        val connection = runCatching { manager.openDevice(device) }.getOrNull()
            ?: throw PtpLinkException("无法打开 USB 相机（可能被其他应用占用）")
        val claimed = runCatching { connection.claimInterface(ptp.usbInterface, true) }.getOrDefault(false)
        if (!claimed) {
            runCatching { connection.close() }
            throw PtpLinkException("无法占用 USB 相机接口（可能被系统或其他应用占用）")
        }
        log(
            "usb pipe opened ${device.deviceName} vid=0x%04X pid=0x%04X iface=%d class=%d out=0x%02X in=0x%02X".format(
                device.vendorId, device.productId, ptp.usbInterface.id, ptp.usbInterface.interfaceClass,
                ptp.out.address, ptp.inEndpoint.address,
            )
        )
        return AndroidUsbPtpPipe(connection, ptp.usbInterface, ptp.out, ptp.inEndpoint, ::log)
    }

    override fun endpointFor(device: UsbCameraDevice): CameraEndpoint {
        val raw = runCatching { usbManager?.deviceList?.values?.firstOrNull { it.deviceId == device.deviceId } }.getOrNull()
        @Suppress("DEPRECATION")
        val serial = runCatching { raw?.serialNumber }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }
        return CameraEndpoint(
            host = "usb",
            port = 0,
            displayName = device.displayName,
            source = "usb",
            link = CameraLink.USB,
            usbDeviceId = device.deviceId,
            usbVendorId = device.vendorId,
            usbProductId = device.productId,
            usbDeviceName = device.deviceName,
            usbSerial = serial,
        )
    }

    /**
     * Prefers a USB Still Image Capture PTP interface (class 6, subclass 1, protocol 1 = PIMA 15740) with bulk
     * IN/OUT endpoints. Nikon devices may additionally expose the PTP pipe on a vendor-specific interface;
     * mass-storage / audio / HID-like interfaces are never selected.
     */
    private fun findPtpInterface(device: UsbDevice): PtpInterface? {
        var fallback: PtpInterface? = null
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            var out: UsbEndpoint? = null
            var inp: UsbEndpoint? = null
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                if (ep.direction == UsbConstants.USB_DIR_OUT && out == null) out = ep
                if (ep.direction == UsbConstants.USB_DIR_IN && inp == null) inp = ep
            }
            val candidate = if (out != null && inp != null) PtpInterface(intf, out, inp) else null
            if (candidate != null) {
                val stillImagePtp = intf.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE &&
                    intf.interfaceSubclass == STILL_IMAGE_SUBCLASS &&
                    intf.interfaceProtocol == STILL_IMAGE_PROTOCOL_PTP
                if (stillImagePtp) return candidate
                val nikonFallbackClass = intf.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE ||
                    intf.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC
                if (fallback == null && device.vendorId == NIKON_VENDOR_ID && nikonFallbackClass) fallback = candidate
            }
        }
        return fallback
    }

    private fun log(message: String) {
        android.util.Log.i(LOG_TAG, message)
    }
}
