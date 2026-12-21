package com.nikonst.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Two-level (memory LRU + disk) camera thumbnail cache; local thumbnails use the memory LRU only. */
class ThumbnailStore(private val context: Context) {
    private val thumbDir = File(context.cacheDir, "camera_thumbs_v1").apply { mkdirs() }

    private val thumbMemory = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }
    private val localMemory = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun getThumb(key: String): ImageBitmap? = thumbMemory.get(key)
    fun getLocal(key: String): ImageBitmap? = localMemory.get(key)

    /**
     * Loads a 360px thumbnail. [orientationFetcher] supplies the EXIF orientation of the camera original (the
     * camera's large thumbnail has no EXIF); it is cached in a sidecar file next to the disk thumbnail.
     */
    suspend fun loadCameraThumb(
        key: String,
        orientationFetcher: (suspend () -> Int?)? = null,
        fetcher: suspend () -> ByteArray?,
    ): ImageBitmap? {
        thumbMemory.get(key)?.let { return it }
        val f = diskFile(key)
        if (f.exists() && f.length() > 0) {
            val bytes = withContext(Dispatchers.IO) { runCatching { f.readBytes() }.getOrNull() }
            if (bytes != null && bytes.isNotEmpty()) {
                val orientation = resolveOrientation(key, orientationFetcher)
                val bmp = withContext(Dispatchers.IO) { decodeSampled(bytes, 360, orientation) }
                if (bmp != null) {
                    thumbMemory.put(key, bmp)
                    return bmp
                }
            }
        }
        val bytes = fetcher() ?: return null
        val orientation = resolveOrientation(key, orientationFetcher)
        val bmp = withContext(Dispatchers.IO) { decodeSampled(bytes, 360, orientation) } ?: return null
        withContext(Dispatchers.IO) {
            runCatching { f.writeBytes(bytes) }
        }
        thumbMemory.put(key, bmp)
        return bmp
    }

    fun putLocalThumb(key: String, bitmap: ImageBitmap) {
        localMemory.put(key, bitmap)
    }

    fun clearMemory() {
        thumbMemory.evictAll()
        localMemory.evictAll()
    }

    fun clearDisk() {
        runCatching { thumbDir.listFiles()?.forEach { it.delete() } }
    }

    fun diskSizeBytes(): Long = runCatching { thumbDir.listFiles()?.filter { it.extension == "jpg" }?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)

    private suspend fun resolveOrientation(key: String, orientationFetcher: (suspend () -> Int?)?): Int {
        storedOrientation(key)?.let { return it }
        val fetched = orientationFetcher?.invoke()
        if (fetched != null) saveOrientation(key, fetched)
        return fetched ?: 1
    }

    private fun storedOrientation(key: String): Int? {
        val f = File(thumbDir, digest(key) + ".ori")
        if (!f.exists()) return null
        return runCatching { f.readText().trim().toIntOrNull()?.takeIf { it in 1..8 } }.getOrNull()
    }

    private fun saveOrientation(key: String, orientation: Int) {
        if (orientation !in 1..8) return
        runCatching { File(thumbDir, digest(key) + ".ori").writeText(orientation.toString()) }
    }

    private fun digest(key: String): String =
        MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun diskFile(key: String): File = File(thumbDir, digest(key) + ".jpg")

    companion object {
        /** Decodes JPEG bytes down to [maxDim] and applies the EXIF [orientation] (1..8). */
        fun decodeSampled(bytes: ByteArray, maxDim: Int, orientation: Int = 1): ImageBitmap? {
            if (bytes.isEmpty()) return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDim)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp: Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
                finishDecode(bmp, maxDim, orientation)
            }.getOrNull()
        }

        /** Stream variant: [open] must return a fresh InputStream each call (bounds pass + decode pass). */
        fun decodeSampled(open: () -> InputStream?, maxDim: Int, orientation: Int = 1): ImageBitmap? {
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                (open() ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDim)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp: Bitmap = open()?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
                finishDecode(bmp, maxDim, orientation)
            }.getOrNull()
        }

        /**
         * Decodes at the highest practical resolution for zoomed viewing: full size when the heap budget allows,
         * otherwise the largest power-of-two downsample that still beats [minLongSide]. EXIF [orientation] is
         * applied. Returns null when the source cannot meaningfully beat [minLongSide] or memory is too tight.
         */
        fun decodeHighRes(bytes: ByteArray, orientation: Int = 1, minLongSide: Int): ImageBitmap? {
            if (bytes.isEmpty()) return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                val sample = highResSampleSize(bounds.outWidth, bounds.outHeight, orientation, minLongSide) ?: return null
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp: Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
                applyOrientation(bmp, orientation).asImageBitmap()
            }.getOrNull()
        }

        /** Stream variant of [decodeHighRes]; [open] must return a fresh InputStream each call. */
        fun decodeHighRes(open: () -> InputStream?, orientation: Int = 1, minLongSide: Int): ImageBitmap? {
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                (open() ?: return null).use { BitmapFactory.decodeStream(it, null, bounds) }
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                val sample = highResSampleSize(bounds.outWidth, bounds.outHeight, orientation, minLongSide) ?: return null
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp: Bitmap = (open() ?: return null).use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
                applyOrientation(bmp, orientation).asImageBitmap()
            }.getOrNull()
        }

        private fun highResSampleSize(w: Int, h: Int, orientation: Int, minLongSide: Int): Int? {
            var sample = 1
            val rotates = orientation in 2..8
            val available = availableHeap()
            while (sample <= 8) {
                val sw = (w / sample).coerceAtLeast(1)
                val sh = (h / sample).coerceAtLeast(1)
                if (maxOf(sw, sh) <= minLongSide * 1.1f) return null
                val pixels = sw.toLong() * sh
                // Output bitmap plus the rotated copy created during orientation (if any) and some headroom.
                val needed = pixels * 4L * (if (rotates) 2 else 1) + 16L * 1024 * 1024
                if (needed <= available) return sample
                sample *= 2
            }
            return null
        }

        private fun availableHeap(): Long {
            val rt = Runtime.getRuntime()
            val max = rt.maxMemory()
            var used = rt.totalMemory() - rt.freeMemory()
            if (max - used < max / 3) {
                // Reclaim replaced viewer bitmaps before judging whether a full-size decode fits.
                System.gc()
                used = rt.totalMemory() - rt.freeMemory()
            }
            return (max - used).coerceAtLeast(0)
        }

        private fun sampleSize(width: Int, height: Int, maxDim: Int): Int {
            var sample = 1
            val longSide = maxOf(width, height)
            while (longSide / (sample * 2) >= maxDim) sample *= 2
            return sample
        }

        private fun finishDecode(bmp: Bitmap, maxDim: Int, orientation: Int): ImageBitmap {
            var out = bmp
            val longSide = maxOf(out.width, out.height)
            if (longSide > maxDim) {
                val scale = maxDim.toFloat() / longSide
                val scaled = Bitmap.createScaledBitmap(
                    out,
                    (out.width * scale).toInt().coerceAtLeast(1),
                    (out.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
                if (scaled !== out) out.recycle()
                out = scaled
            }
            out = applyOrientation(out, orientation)
            return out.asImageBitmap()
        }

        private fun applyOrientation(bmp: Bitmap, orientation: Int): Bitmap {
            if (orientation !in 2..8) return bmp
            val matrix = Matrix()
            when (orientation) {
                2 -> matrix.setScale(-1f, 1f)
                3 -> matrix.setRotate(180f)
                4 -> matrix.setScale(1f, -1f)
                5 -> {
                    matrix.setRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                6 -> matrix.setRotate(90f)
                7 -> {
                    matrix.setRotate(-90f)
                    matrix.postScale(-1f, 1f)
                }
                8 -> matrix.setRotate(-90f)
            }
            val rotated = runCatching { Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true) }.getOrNull() ?: return bmp
            if (rotated !== bmp) bmp.recycle()
            return rotated
        }
    }
}
