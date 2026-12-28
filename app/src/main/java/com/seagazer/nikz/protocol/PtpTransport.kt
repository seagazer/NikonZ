package com.seagazer.nikz.protocol

/**
 * Transport-agnostic PTP command channel shared by PTP/IP ([PtpIpConnection]) and PTP/USB
 * ([PtpUsbConnection]). All calls are blocking and serialized by the transport; callers run them on IO.
 */
interface PtpTransport {
    /** Display/log identifier: the IP host for PTP/IP, the USB device path for PTP/USB. */
    val host: String
    val port: Int

    /** Stable 16-byte camera identity used for cache keys and `.part` file names. */
    val cameraGuid: ByteArray
    val cameraName: String
    val isOpen: Boolean

    /** Connects and opens the PTP session. */
    fun open(): PtpResponse

    /** Sends a command-only transaction and returns the camera response. PTP error codes are not exceptions. */
    fun command(opcode: Int, params: List<Long> = emptyList(), timeoutMs: Int = 0): PtpResponse

    /**
     * Runs a data-in transaction, streaming payload bytes into [onData] (which may write to disk).
     * PTP error responses are returned in [PtpDataResult.code]; transport/protocol errors are thrown.
     */
    fun dataIn(
        opcode: Int,
        params: List<Long> = emptyList(),
        maxBytes: Long,
        timeoutMs: Int = 0,
        onData: (ByteArray, Int, Int) -> Unit,
    ): PtpDataResult

    /**
     * Runs a data-out transaction (e.g. SetDevicePropValue): the command is followed by [data] sent from
     * host to camera, then the camera response is returned. PTP error codes are not exceptions.
     */
    fun dataOut(
        opcode: Int,
        params: List<Long> = emptyList(),
        data: ByteArray,
        timeoutMs: Int = 0,
    ): PtpResponse

    /** Closes the connection. When [closeSession] is true a best-effort CloseSession is sent first. */
    fun close(closeSession: Boolean = true)
}
