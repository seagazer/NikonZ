package com.seagazer.nikz

import android.content.Context
import android.util.Log
import com.seagazer.nikz.connection.CameraSessionManager
import com.seagazer.nikz.data.AndroidDownloadSinkFactory
import com.seagazer.nikz.data.AppPreferences
import com.seagazer.nikz.data.LocalGalleryRepository
import com.seagazer.nikz.data.ThumbnailStore
import com.seagazer.nikz.data.WifiPerfLock
import com.seagazer.nikz.discovery.CameraDiscovery
import com.seagazer.nikz.discovery.WifiNetworks
import com.seagazer.nikz.transfer.TransferEngine
import com.seagazer.nikz.usb.UsbCameraManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs = AppPreferences(appContext)
    val gallery = LocalGalleryRepository(appContext)
    val thumbnails = ThumbnailStore(appContext)
    val wifiPerfLock = WifiPerfLock(appContext)
    val discovery = CameraDiscovery(appContext)
    val usb = UsbCameraManager(appContext)
    val session = CameraSessionManager(
        scope = appScope,
        prefs = prefs,
        log = { message -> Log.i("NikonSt", message) },
        socketFactoryFor = { host, local -> WifiNetworks.socketFactoryForHost(appContext, host, local) },
        usbPipeFactory = { endpoint -> usb.openPipe(endpoint) },
    )
    val transfer = TransferEngine(
        scope = appScope,
        source = session,
        sinkFactory = AndroidDownloadSinkFactory(appContext, gallery),
    )

    init {
        // USB device enumeration is a binder call; keep it off the main thread during app launch.
        appScope.launch(Dispatchers.IO) { usb.refresh() }
    }
}
