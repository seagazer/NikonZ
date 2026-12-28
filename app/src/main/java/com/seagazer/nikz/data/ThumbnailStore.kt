package com.seagazer.nikz.data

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

/**
 * Two-level (memory LRU + disk) camera thumbnail cache; local thumbnails use the memory LRU only.
 *
 * The memory caches are the single source of truth for the UI thumbnail maps: [onCameraEvicted] /
 * [onLocalEvicted] fire when an entry leaves the LRU so callers can drop the matching map key instead of
 * pinning evicted bitmaps in a second, larger map.
 */
class ThumbnailStore(private val context: Context) {
    private val thumbDir = File(context.cacheDir, "camera_thumbs_v1")

    @Volatile var onCameraEvicted: ((String) -> Unit)? = null
    @Volatile var onLocalEvicted: ((Long) -> Unit)? = null

    private val thumbMemory = object : LruCache<String, ImageBitmap>(CAMERA_MEMORY_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = bytesOf(value)
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: ImageBitmap, newValue: ImageBitmap?) {
            if (evicted && newValue == null) onCameraEvicted?.invoke(key)
        }
    }
    private val localMemory = object : LruCache<Long, ImageBitmap>(LOCAL_MEMORY_BYTES) {
        override fun sizeOf(key: Long, value: ImageBitmap): Int = bytesOf(value)
        override fun entryRemoved(evicted: Boolean, key: Long, oldValue: ImageBitmap, newValue: ImageBitmap?) {
            if (evicted && newValue == null) onLocalEvicted?.invoke(key)
        }
    }

    fun getThumb(key: String): ImageBitmap? = thumbMemory.get(key)
    fun getLocal(id: Long): ImageBitmap? = localMemory.get(id)

    fun putLocalThumb(id: Long, bitmap: ImageBitmap) {
        localMemory.put(id, bitmap)
    }

    fun removeCamera(key: String) {
        thumbMemory.remove(key)
    }

    fun removeLocal(id: Long) {
        localMemory.remove(id)
    }

    /**
     * Loads a 360px camera thumbnail. [orientationFetcher] supplies the EXIF orientation of the camera original
     * (the camera's large thumbnail has no EXIF); it is cached in a sidecar file next to the disk thumbnail.
     * The orientation is resolved before the (larger) thumbnail fetch so a cancelled scroll-away request loses
     * at most the 32 KB header read. Callers that need the fetched bytes cached even when the requesting cell
     * scrolls off should run this inside a NonCancellable section.
     */
    suspend fun loadCameraThumb(
        key: String,
        orientationFetcher: (suspend () -> Int?)? = null,
        fetcher: suspend () -> ByteArray?,
    ): ImageBitmap? {
        thumbMemory.get(key)?.let { return it }
        val f = diskFile(key)
        val diskBytes = withContext(Dispatchers.IO) {
            if (f.exists() && f.length() > 0) runCatching { f.readBytes() }.getOrNull() else null
        }
        if (diskBytes != null && diskBytes.isNotEmpty()) {
            val orientation = resolveOrientation(key, orientationFetcher)
            val bmp = withContext(Dispatchers.Default) { decodeSampled(diskBytes, THUMB_MAX_DIM, orientation) }
            if (bmp != null) {
                thumbMemory.put(key, bmp)
                return bmp
            }
        }
        val orientation = resolveOrientation(key, orientationFetcher)
        val bytes = fetcher() ?: return null
        val bmp = withContext(Dispatchers.Default) { decodeSampled(bytes, THUMB_MAX_DIM, orientation) } ?: return null
        withContext(Dispatchers.IO) {
            runCatching {
                thumbDir.mkdirs()
                f.writeBytes(bytes)
            }
        }
        thumbMemory.put(key, bmp)
        return bmp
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
        if (fetched != null && fetched in 1..8) {
            withContext(Dispatchers.IO) { saveOrientation(key, fetched) }
            return fetched
        }
        return 1
    }

    private suspend fun storedOrientation(key: String): Int? = withContext(Dispatchers.IO) {
        val f = File(thumbDir, digest(key) + ".ori")
        if (!f.exists()) return@withContext null
        runCatching { f.readText().trim().toIntOrNull()?.takeIf { it in 1..8 } }.getOrNull()
    }

    private fun saveOrientation(key: String, orientation: Int) {
        if (orientation !in 1..8) return
        runCatching {
            thumbDir.mkdirs()
            File(thumbDir, digest(key) + ".ori").writeText(orientation.toString())
        }
    }

    private fun diskFile(key: String): File = File(thumbDir, digest(key) + ".jpg")

    private fun digest(key: String): String {
        val md = digestLocal.get() ?: MessageDigest.getInstance("SHA-1").also { digestLocal.set(it) }
        md.reset()
        val bytes = md.digest(key.toByteArray(Charsets.UTF_8))
        val hex = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hex[i * 2] = HEX_DIGITS[v ushr 4]
            hex[i * 2 + 1] = HEX_DIGITS[v and 0x0F]
        }
        return String(hex)
    }

    private fun bytesOf(value: ImageBitmap): Int = value.width * value.height * 4

    companion object {
        /** Camera thumbnails are decoded from the body's 640 px large thumb down to 360 px. */
        const val THUMB_MAX_DIM = 360

        private const val CAMERA_MEMORY_BYTES = 16 * 1024 * 1024
        private const val LOCAL_MEMORY_BYTES = 24 * 1024 * 1024

        private val HEX_DIGITS = "0123456789abcdef".toCharArray()
        private val digestLocal = ThreadLocal<MessageDigest>()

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
         * Stream variant when the caller already parsed the bounds (e.g. from the head prefix it read for
         * EXIF): decodes with a single stream open instead of an extra bounds pass through the provider.
         */
        fun decodeSampled(open: () -> InputStream?, maxDim: Int, orientation: Int, sampleSize: Int): ImageBitmap? {
            return runCatching {
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize.coerceAtLeast(1)
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp: Bitmap = open()?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
                finishDecode(bmp, maxDim, orientation)
            }.getOrNull()
        }

        /**
         * Live-view frame decode: power-of-two sampling only, without a second createScaledBitmap copy. At
         * ~10 fps the extra full-size decode + scale copy would double per-frame allocations and add main
         * contention; the result is bounded by [maxLongSide] and drawn scaled by the GPU.
         */
        fun decodeLiveFrame(bytes: ByteArray, maxLongSide: Int = 2048): ImageBitmap? {
            if (bytes.isEmpty()) return null
            return runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val w = bounds.outWidth
                val h = bounds.outHeight
                if (w <= 0 || h <= 0) return null
                var sample = 1
                while (maxOf(w, h) / sample > maxLongSide && sample < 16) sample *= 2
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val bmp: Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
                bmp.asImageBitmap()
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
            val maxHeap = Runtime.getRuntime().maxMemory()
            // Output bitmap plus the rotated copy created during orientation (if any) and headroom scaled to
            // the device heap so tight devices fall back to a smaller HD decode instead of thrashing GC.
            val headroom = maxOf(16L * 1024 * 1024, maxHeap / 8)
            while (sample <= 8) {
                val sw = (w / sample).coerceAtLeast(1)
                val sh = (h / sample).coerceAtLeast(1)
                if (maxOf(sw, sh) <= minLongSide * 1.1f) return null
                val pixels = sw.toLong() * sh
                val needed = pixels * 4L * (if (rotates) 2 else 1) + headroom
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

        /** Largest power-of-two sample size that keeps the long side at or above [maxDim]. */
        fun sampleSize(width: Int, height: Int, maxDim: Int): Int {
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
