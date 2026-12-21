package com.nikonst.app

import android.content.Context
import android.util.Log
import com.nikonst.app.connection.CameraSessionManager
import com.nikonst.app.data.AndroidDownloadSinkFactory
import com.nikonst.app.data.AppPreferences
import com.nikonst.app.data.LocalGalleryRepository
import com.nikonst.app.data.ThumbnailStore
import com.nikonst.app.discovery.CameraDiscovery
import com.nikonst.app.transfer.TransferEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AppContainer(context: Context) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val prefs = AppPreferences(context)
    val gallery = LocalGalleryRepository(context)
    val thumbnails = ThumbnailStore(context)
    val discovery = CameraDiscovery(context)
    val session = CameraSessionManager(appScope, prefs, log = { message -> Log.i("NikonSt", message) })
    val transfer = TransferEngine(
        scope = appScope,
        source = session,
        sinkFactory = AndroidDownloadSinkFactory(context, gallery),
    )
}
