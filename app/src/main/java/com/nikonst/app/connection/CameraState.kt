package com.nikonst.app.connection

import com.nikonst.app.protocol.AccessMode
import com.nikonst.app.protocol.CameraDeviceInfo
import com.nikonst.app.protocol.MediaListing
import com.nikonst.app.protocol.PairingPrompt

data class CameraEndpoint(
    val host: String,
    val port: Int = 15740,
    val localAddress: String? = null,
    val displayName: String? = null,
    val source: String = "scan",
) {
    val addressLabel: String get() = "$host:$port"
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

val CameraState.isConnected: Boolean get() = this is CameraState.Connected
val CameraState.isBusy: Boolean
    get() = this is CameraState.Connecting || this is CameraState.Reconnecting || this is CameraState.PairingConfirming
