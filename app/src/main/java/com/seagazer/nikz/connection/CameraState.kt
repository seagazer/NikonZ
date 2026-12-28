package com.seagazer.nikz.connection

import com.seagazer.nikz.protocol.AccessMode
import com.seagazer.nikz.protocol.CameraDeviceInfo
import com.seagazer.nikz.protocol.MediaListing
import com.seagazer.nikz.protocol.PairingPrompt

/** How the phone talks to the camera: PTP/IP over Wi-Fi/Ethernet, or PTP over USB (USB Host). */
enum class CameraLink { WIFI, USB }

data class CameraEndpoint(
    val host: String,
    val port: Int = 15740,
    val localAddress: String? = null,
    val displayName: String? = null,
    val source: String = "scan",
    val link: CameraLink = CameraLink.WIFI,
    val usbDeviceId: Int? = null,
    val usbVendorId: Int? = null,
    val usbProductId: Int? = null,
    val usbDeviceName: String? = null,
    val usbSerial: String? = null,
) {
    val isUsb: Boolean get() = link == CameraLink.USB
    val addressLabel: String get() = if (isUsb) "USB" else "$host:$port"
    val logLabel: String get() = if (isUsb) "usb:${usbDeviceName ?: "device"}" else "$host:$port"
}

sealed interface CameraState {
    data object Idle : CameraState
    data class Connecting(val message: String) : CameraState
    data class PairingRequired(
        val cameraName: String,
        val prompt: PairingPrompt,
    ) : CameraState

    data class PairingConfirming(val message: String) : CameraState
    data class Reconnecting(val message: String) : CameraState

    data class Connected(
        val cameraName: String,
        val info: CameraDeviceInfo?,
        val mode: AccessMode,
        val listing: MediaListing,
        val endpoint: CameraEndpoint,
        val cameraKey: String,
        val refreshing: Boolean = false,
    ) : CameraState

    data class Failed(
        val message: String,
        val hint: String? = null,
        val retryable: Boolean = true,
        val needsReset: Boolean = false,
    ) : CameraState
}

