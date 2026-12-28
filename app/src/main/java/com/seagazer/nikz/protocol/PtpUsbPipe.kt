package com.seagazer.nikz.protocol

import java.io.IOException

/**
 * Blocking USB bulk pipe for PTP/USB (USB Still Image Capture class, PIMA 15740).
 * On Android it is backed by [android.hardware.usb.UsbDeviceConnection.bulkTransfer]; JVM tests inject an
 * in-memory mock camera. All calls are serialized by [PtpUsbConnection].
 */
interface PtpUsbPipe {
    /** Writes all [length] bytes to the bulk OUT endpoint; returns the number written or throws [IOException]. */
    @Throws(IOException::class)
    fun bulkOut(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int

    /** Reads up to [length] bytes from the bulk IN endpoint; returns the number read (0 allowed) or throws [IOException]. */
    @Throws(IOException::class)
    fun bulkIn(buffer: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int

    /** Closes the underlying USB connection/interface. Safe to call multiple times. */
    fun close()
}

/** Stable 16-byte camera key for PTP/USB devices (USB PTP has no PTP/IP camera GUID). */
object UsbCameraIdentity {
    fun guid(vendorId: Int?, productId: Int?, serialOrName: String?): ByteArray {
        val material = "nikon-usb|${vendorId ?: 0}|${productId ?: 0}|${serialOrName.orEmpty()}"
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        return digest.copyOfRange(0, 16)
    }
}
