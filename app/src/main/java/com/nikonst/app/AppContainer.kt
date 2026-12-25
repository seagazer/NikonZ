package com.nikonst.app

import android.content.Context
import android.util.Log
import com.nikonst.app.connection.CameraSessionManager
import com.nikonst.app.data.AndroidDownloadSinkFactory
import com.nikonst.app.data.AppPreferences
import com.nikonst.app.data.LocalGalleryRepository
import com.nikonst.app.data.ThumbnailStore
import com.nikonst.app.data.WifiPerfLock
import com.nikonst.app.discovery.CameraDiscovery
import com.nikonst.app.discovery.WifiNetworks
import com.nikonst.app.transfer.TransferEngine
import com.nikonst.app.usb.UsbCameraManager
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
