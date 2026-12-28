package com.seagazer.nikz.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import com.seagazer.nikz.protocol.PtpUsb
import com.seagazer.nikz.protocol.PtpUsbPipe
import java.io.IOException

/**
 * [PtpUsbPipe] backed by Android's [UsbDeviceConnection.bulkTransfer]. Each call is chunked to at most
 * [PtpUsb.MAX_TRANSFER] bytes (the platform's safe per-transfer limit on older releases). The PTP layer
 * serializes all calls; a lock here keeps [close] safe when it races an in-flight transfer.
 */
class AndroidUsbPtpPipe(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    private val outEndpoint: UsbEndpoint,
    private val inEndpoint: UsbEndpoint,
    private val log: (String) -> Unit = {},
) : PtpUsbPipe {
    private val ioLock = Any()

    @Volatile private var closed = false

    override fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int = synchronized(ioLock) {
        if (closed) throw IOException("USB 连接已关闭")
        var done = 0
        while (done < length) {
            val chunk = minOf(length - done, PtpUsb.MAX_TRANSFER)
            val n = connection.bulkTransfer(outEndpoint, buffer, offset + done, chunk, timeoutMs)
            if (n <= 0) throw IOException(if (n < 0) "USB 写入超时或设备已断开" else "USB 写入 0 字节")
            done += n
        }
        done
    }

    override fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int = synchronized(ioLock) {
        if (closed) throw IOException("USB 连接已关闭")
        val chunk = minOf(length, PtpUsb.MAX_TRANSFER)
        var n = connection.bulkTransfer(inEndpoint, buffer, offset, chunk, timeoutMs)
        if (n == 0) {
            // A zero-length packet from the previous data-out phase can surface as an empty read; retry once.
            n = connection.bulkTransfer(inEndpoint, buffer, offset, chunk, timeoutMs)
        }
        if (n < 0) throw IOException("USB 读取超时或设备已断开")
        n
    }

    override fun close() {
        synchronized(ioLock) {
            if (closed) return
            closed = true
            runCatching { connection.releaseInterface(usbInterface) }
            runCatching { connection.close() }
            log("usb pipe closed")
        }
    }
}
