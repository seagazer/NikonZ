package com.seagazer.nikz.data

import android.content.Context
import android.net.wifi.WifiManager

/** Keeps the Wi-Fi radio in low-latency mode while transfers run, avoiding power-save stalls between chunks. */
class WifiPerfLock(context: Context) {
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var lock: WifiManager.WifiLock? = null

    @Synchronized
    fun acquire() {
        if (lock?.isHeld == true) return
        val created = runCatching { wifi?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "NikonST:transfer") }.getOrNull() ?: return
        created.setReferenceCounted(false)
        runCatching { created.acquire() }.onSuccess { lock = created }
    }

    @Synchronized
    fun release() {
        val held = lock ?: return
        runCatching { if (held.isHeld) held.release() }
        lock = null
    }
}
