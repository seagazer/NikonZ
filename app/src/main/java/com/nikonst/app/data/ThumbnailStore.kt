package com.nikonst.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Two-level (memory LRU + disk) thumbnail cache and a small preview memory cache. */
class ThumbnailStore(private val context: Context) {
    private val thumbDir = File(context.cacheDir, "camera_thumbs_v1").apply { mkdirs() }

    private val thumbMemory = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val previewMemory = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val localMemory = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun getThumb(key: String): ImageBitmap? = thumbMemory.get(key)
    fun getPreview(key: String): ImageBitmap? = previewMemory.get(key)
    fun getLocal(key: String): ImageBitmap? = localMemory.get(key)

    fun diskCachedThumb(key: String): ImageBitmap? {
        val f = diskFile(key)
        if (!f.exists() || f.length() == 0L) return null
        val bmp = runCatching { decodeSampled(f.readBytes(), 360) }.getOrNull() ?: return null
        thumbMemory.put(key, bmp)
        return bmp
    }

    suspend fun loadCameraThumb(key: String, fetcher: suspend () -> ByteArray?): ImageBitmap? {
        thumbMemory.get(key)?.let { return it }
        val fromDisk = withContext(Dispatchers.IO) { diskCachedThumb(key) }
        if (fromDisk != null) return fromDisk
        val bytes = fetcher() ?: return null
        val bmp = withContext(Dispatchers.IO) { decodeSampled(bytes, 360) } ?: return null
        withContext(Dispatchers.IO) {
            runCatching { diskFile(key).writeBytes(bytes) }
        }
        thumbMemory.put(key, bmp)
        return bmp
    }

    suspend fun loadCameraPreview(key: String, fetcher: suspend () -> ByteArray?): ImageBitmap? {
        previewMemory.get(key)?.let { return it }
        val bytes = fetcher() ?: return null
        val bmp = withContext(Dispatchers.IO) { decodeSampled(bytes, 1800) } ?: return null
        previewMemory.put(key, bmp)
        return bmp
    }

    fun putPreview(key: String, bitmap: ImageBitmap) {
        previewMemory.put(key, bitmap)
    }

    fun putLocalThumb(key: String, bitmap: ImageBitmap) {
        localMemory.put(key, bitmap)
    }

    fun clearMemory() {
        thumbMemory.evictAll()
        previewMemory.evictAll()
        localMemory.evictAll()
    }

    suspend fun loadLocalPreview(repository: LocalGalleryRepository, key: String, uri: Uri, sizePx: Int = 1800): ImageBitmap? {
        localMemory.get(key)?.let { return it }
        val bmp = repository.loadThumbnail(uri, sizePx) ?: return null
        localMemory.put(key, bmp)
        return bmp
    }

    fun clearDisk() {
        runCatching { thumbDir.listFiles()?.forEach { it.delete() } }
    }

    fun diskSizeBytes(): Long = runCatching { thumbDir.listFiles()?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)

    private fun diskFile(key: String): File {
        val digest = MessageDigest.getInstance("SHA-1").digest(key.toByteArray())
        val name = digest.joinToString("") { "%02x".format(it) } + ".jpg"
        return File(thumbDir, name)
    }

    companion object {
        fun decodeSampled(bytes: ByteArray, maxDim: Int): ImageBitmap? {
            if (bytes.isEmpty()) return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxDim && bounds.outHeight / (sample * 2) >= maxDim) sample *= 2
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp: Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
                // Downscale further when only one dimension exceeds the limit (e.g. panoramas).
                val longSide = maxOf(bmp.width, bmp.height)
                if (longSide > maxDim) {
                    val scale = maxDim.toFloat() / longSide
                    val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt().coerceAtLeast(1), (bmp.height * scale).toInt().coerceAtLeast(1), true)
                    if (scaled !== bmp) bmp.recycle()
                    scaled.asImageBitmap()
                } else {
                    bmp.asImageBitmap()
                }
            }.getOrNull()
        }
    }
}
