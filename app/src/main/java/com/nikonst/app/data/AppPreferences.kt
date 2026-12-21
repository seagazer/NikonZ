package com.nikonst.app.data

import android.content.Context
import android.os.Build
import com.nikonst.app.connection.CameraEndpoint
import java.security.SecureRandom

class AppPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("nikonst_prefs", Context.MODE_PRIVATE)

    fun hostGuid(): ByteArray {
        val saved = prefs.getString(KEY_HOST_GUID, null)
        if (saved != null && saved.length == 32) {
            val bytes = hexToBytesOrNull(saved)
            if (bytes != null) return bytes
        }
        val created = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit().putString(KEY_HOST_GUID, bytesToHex(created)).apply()
        return created
    }

    fun resetHostIdentity() {
        val created = ByteArray(16).also { SecureRandom().nextBytes(it) }
        prefs.edit()
            .putString(KEY_HOST_GUID, bytesToHex(created))
            .putStringSet(KEY_PAIRED_CAMERAS, emptySet())
            .apply()
    }

    var hostName: String
        get() = prefs.getString(KEY_HOST_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultHostName()
        set(value) {
            val clean = value.trim().take(24).ifBlank { defaultHostName() }
            prefs.edit().putString(KEY_HOST_NAME, clean).apply()
        }

    private fun defaultHostName(): String {
        val model = Build.MODEL.replace(Regex("[^A-Za-z0-9-]"), "").take(12).ifBlank { "Android" }
        return "NikonST-$model"
    }

    fun isCameraPaired(cameraKey: String): Boolean = pairedCameras().contains(cameraKey)

    fun markCameraPaired(cameraKey: String) {
        if (cameraKey.isBlank()) return
        prefs.edit().putStringSet(KEY_PAIRED_CAMERAS, pairedCameras() + cameraKey).apply()
    }

    fun forgetPairedCamera(cameraKey: String) {
        prefs.edit().putStringSet(KEY_PAIRED_CAMERAS, pairedCameras() - cameraKey).apply()
    }

    private fun pairedCameras(): Set<String> = prefs.getStringSet(KEY_PAIRED_CAMERAS, emptySet())?.toSet() ?: emptySet()

    fun saveLastEndpoint(endpoint: CameraEndpoint, cameraName: String) {
        prefs.edit()
            .putString(KEY_LAST_HOST, endpoint.host)
            .putInt(KEY_LAST_PORT, endpoint.port)
            .putString(KEY_LAST_LOCAL, endpoint.localAddress)
            .putString(KEY_LAST_NAME, cameraName)
            .apply()
    }

    fun loadLastEndpoint(): CameraEndpoint? {
        val host = prefs.getString(KEY_LAST_HOST, null)?.takeIf { it.isNotBlank() } ?: return null
        return CameraEndpoint(
            host = host,
            port = prefs.getInt(KEY_LAST_PORT, 15740).takeIf { it in 1..65535 } ?: 15740,
            localAddress = prefs.getString(KEY_LAST_LOCAL, null)?.takeIf { it.isNotBlank() },
            displayName = prefs.getString(KEY_LAST_NAME, null),
            source = "recent",
        )
    }

    fun clearLastEndpoint() {
        prefs.edit().remove(KEY_LAST_HOST).remove(KEY_LAST_PORT).remove(KEY_LAST_LOCAL).remove(KEY_LAST_NAME).apply()
    }

    fun setString(key: String, value: String?) {
        prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
    }

    fun getString(key: String): String? = prefs.getString(key, null)

    companion object {
        private const val KEY_HOST_GUID = "host_guid"
        private const val KEY_HOST_NAME = "host_name"
        private const val KEY_PAIRED_CAMERAS = "paired_cameras"
        private const val KEY_LAST_HOST = "last_host"
        private const val KEY_LAST_PORT = "last_port"
        private const val KEY_LAST_LOCAL = "last_local"
        private const val KEY_LAST_NAME = "last_name"

        fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

        fun hexToBytesOrNull(hex: String): ByteArray? {
            if (hex.length % 2 != 0) return null
            return try {
                ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            } catch (_: Exception) {
                null
            }
        }
    }
}
