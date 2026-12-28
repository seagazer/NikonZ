package com.seagazer.nikz.data

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.seagazer.nikz.protocol.CameraMedia
import com.seagazer.nikz.protocol.DirectPreviewParser
import com.seagazer.nikz.protocol.ExifReader
import com.seagazer.nikz.protocol.PhotoExif
import com.seagazer.nikz.protocol.extractJpeg
import com.seagazer.nikz.protocol.jpegDimensions
import com.seagazer.nikz.transfer.DownloadSink
import com.seagazer.nikz.transfer.DownloadSinkFactory
import com.seagazer.nikz.transfer.PublishedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.roundToInt

data class LocalMedia(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val mimeType: String,
    val size: Long,
    val dateMillis: Long,
    val width: Int,
    val height: Int,
) {
    val isVideo: Boolean get() = mimeType.startsWith("video/")
    val isRaw: Boolean get() = mimeType.contains("nef", true) || mimeType.contains("raw", true) || displayName.uppercase().let { it.endsWith(".NEF") || it.endsWith(".NRW") }
}

class LocalGalleryRepository(private val context: Context) {
    private val resolver get() = context.contentResolver

    companion object {
        val RELATIVE_DIR: String = "${Environment.DIRECTORY_PICTURES}/NikonST"
        private val COLLECTION: Uri = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }

    suspend fun query(): List<LocalMedia> = withContext(Dispatchers.IO) {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND (${MediaStore.MediaColumns.MIME_TYPE} LIKE 'image/%' OR ${MediaStore.MediaColumns.MIME_TYPE} LIKE 'video/%')"
        val out = ArrayList<LocalMedia>()
        runCatching {
            resolver.query(COLLECTION, projection, selection, arrayOf("$RELATIVE_DIR/%"), "${MediaStore.MediaColumns.DATE_TAKEN} DESC, ${MediaStore.MediaColumns.DATE_MODIFIED} DESC")
        }.getOrNull()?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val takenCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN)
            val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val wCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)
            val hCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val name = cursor.getString(nameCol) ?: continue
                val mime = cursor.getString(mimeCol) ?: "application/octet-stream"
                val taken = cursor.getLong(takenCol)
                val modified = cursor.getLong(modifiedCol) * 1000L
                out.add(
                    LocalMedia(
                        id = id,
                        uri = ContentUris.withAppendedId(COLLECTION, id),
                        displayName = name,
                        mimeType = mime,
                        size = cursor.getLong(sizeCol),
                        dateMillis = if (taken > 0) taken else modified,
                        width = cursor.getInt(wCol),
                        height = cursor.getInt(hCol),
                    )
                )
            }
        }
        // Sort by the effective date (DATE_TAKEN falls back to DATE_MODIFIED when MediaStore has no taken time)
        // so date-group headers stay contiguous regardless of how the provider ordered zero-taken rows.
        out.sortWith(compareByDescending<LocalMedia> { it.dateMillis }.thenByDescending { it.id })
        out
    }

    /** Copies the completed .part file into MediaStore Pictures/NikonST and deletes the temp file. */
    suspend fun publish(temp: File, media: CameraMedia): LocalMedia? = withContext(Dispatchers.IO) {
        val size = temp.length()
        val name = uniqueDisplayName(media.fileName)
        val now = System.currentTimeMillis()
        val taken = media.captureTimeMillis?.takeIf { it > 0 } ?: now
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, media.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$RELATIVE_DIR/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.DATE_TAKEN, taken)
            put(MediaStore.MediaColumns.DATE_ADDED, now / 1000)
            put(MediaStore.MediaColumns.DATE_MODIFIED, now / 1000)
        }
        // Insert into the media-specific collection: Recent Android rejects Pictures/ under the generic Files URI.
        val target = if (media.mimeType.startsWith("video/")) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val uri = resolver.insert(target, values) ?: throw IOException("系统图库拒绝了写入请求")
        try {
            val out = resolver.openOutputStream(uri, "w") ?: throw IOException("无法打开系统图库输出流")
            out.use { os ->
                temp.inputStream().use { input -> input.copyTo(os, 256 * 1024) }
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            runCatching { temp.delete() }
            LocalMedia(
                id = ContentUris.parseId(uri),
                uri = uri,
                displayName = name,
                mimeType = media.mimeType,
                size = size,
                dateMillis = taken,
                width = media.width,
                height = media.height,
            )
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    private fun uniqueDisplayName(requested: String): String {
        val clean = requested.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").ifBlank { "NIKONST.JPG" }
        val base = clean.substringBeforeLast('.', clean)
        val ext = clean.substringAfterLast('.', "").let { if (it == clean) "" else ".$it" }
        var candidate = clean
        var n = 1
        while (existsName(candidate)) {
            candidate = "$base (${n})$ext"
            n++
            if (n > 500) break
        }
        return candidate
    }

    private fun existsName(name: String): Boolean {
        val selection = "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?"
        return runCatching {
            resolver.query(COLLECTION, arrayOf(MediaStore.MediaColumns._ID), selection, arrayOf(name, "$RELATIVE_DIR/"), null)?.use { it.moveToFirst() } ?: false
        }.getOrDefault(false)
    }

    suspend fun delete(media: LocalMedia): Boolean = withContext(Dispatchers.IO) {
        runCatching { resolver.delete(media.uri, null, null) > 0 }.getOrDefault(false)
    }

    fun shareIntent(media: LocalMedia): Intent {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = media.mimeType
            putExtra(Intent.EXTRA_STREAM, media.uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return Intent.createChooser(send, "分享照片").apply { addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    fun viewIntent(media: LocalMedia): Intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(media.uri, media.mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Loads a thumbnail for a local media row. Images and RAW files are decoded from the source with EXIF
     * orientation applied so the bitmap keeps the photo's real aspect ratio (MediaStore's thumbnail can be
     * a letterboxed square on some ROMs, which showed as black bars inside the square grid cells); the grid
     * then center-crops it with `ContentScale.Crop` to fill the cell. MediaStore's own thumbnail is only
     * used for videos or when the source decode fails.
     */
    suspend fun loadThumbnail(uri: Uri, sizePx: Int, mimeType: String = "", isRaw: Boolean = false): ImageBitmap? = withContext(Dispatchers.IO) {
        decodeImageThumb(uri, maxOf(sizePx, 512), mimeType, isRaw)?.let { return@withContext it }
        runCatching {
            val bmp: Bitmap = resolver.loadThumbnail(uri, Size(sizePx, sizePx), null)
            bmp.asImageBitmap()
        }.getOrNull()
    }

    private fun decodeImageThumb(uri: Uri, maxDim: Int, mimeType: String, isRaw: Boolean): ImageBitmap? {
        val mime = mimeType.ifBlank { runCatching { resolver.getType(uri) }.getOrNull().orEmpty() }
        if (mime.startsWith("video/")) return null
        if (isRaw) {
            // NEF/TIFF: skip the JPEG bounds attempt and read the larger preview head once.
            val rawHead = readStream(uri, 0, DirectPreviewParser.PREVIEW_HEAD_BYTES) ?: return null
            return decodeEmbeddedThumb(uri, rawHead, maxDim)
        }
        val head = readStream(uri, 0, 128 * 1024) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(head, 0, head.size, bounds) }
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            val orientation = ExifReader.orientation(head)
            // Bounds were already parsed from the head prefix: decode with that sample size in a single stream
            // open instead of letting BitmapFactory re-read the header through the provider for a bounds pass.
            val sample = ThumbnailStore.sampleSize(bounds.outWidth, bounds.outHeight, maxDim)
            val open = { runCatching { resolver.openInputStream(uri) }.getOrNull() }
            return ThumbnailStore.decodeSampled(open, maxDim, orientation, sample)
                ?: ThumbnailStore.decodeSampled(open, maxDim, orientation)
        }
        // RAW (NEF/TIFF) is not decodable by BitmapFactory: use the largest embedded JPEG preview.
        val rawHead = if (head.size >= DirectPreviewParser.PREVIEW_HEAD_BYTES) {
            head
        } else {
            readStream(uri, 0, DirectPreviewParser.PREVIEW_HEAD_BYTES) ?: head
        }
        return decodeEmbeddedThumb(uri, rawHead, maxDim)
    }

    private fun decodeEmbeddedThumb(uri: Uri, rawHead: ByteArray, maxDim: Int): ImageBitmap? {
        val ranges = DirectPreviewParser.findEmbeddedJpegs(rawHead)
        val pick = ranges.filter { it.first >= 0 && it.last >= it.first }
            .maxByOrNull { it.last - it.first } ?: return null
        val len = pick.last - pick.first + 1
        if (len !in 1..DirectPreviewParser.MAX_EMBEDDED_BYTES) return null
        val bytes = if (pick.last < rawHead.size) {
            rawHead.copyOfRange(pick.first.toInt(), (pick.last + 1).toInt())
        } else {
            readStream(uri, pick.first, len.toInt())
        } ?: return null
        val jpeg = extractJpeg(bytes) ?: return null
        val orientation = embeddedOrientation(jpeg, rawHead)
        return ThumbnailStore.decodeSampled(jpeg, maxDim, orientation)
    }

    data class LocalImagePreview(val bitmap: ImageBitmap, val exif: PhotoExif?)

    /** High-resolution decode for the in-app viewer: original JPEG with EXIF orientation, or the embedded JPEG of a RAW. */
    suspend fun loadFullImage(uri: Uri, isRaw: Boolean, isVideo: Boolean, maxDim: Int = 1920): LocalImagePreview? = withContext(Dispatchers.IO) {
        if (isVideo) {
            val frame = runCatching { resolver.loadThumbnail(uri, Size(maxDim, maxDim), null).asImageBitmap() }.getOrNull()
            return@withContext frame?.let { LocalImagePreview(it, null) }
        }
        if (isRaw) {
            // 512 KB head: Z-series NEFs keep the IFDs pointing at the 1620 px / full-size previews at ~289 KB.
            val head = readStream(uri, 0, DirectPreviewParser.PREVIEW_HEAD_BYTES)
            val rawExif = head?.let { ExifReader.read(it) }
            if (head != null) {
                val pick = DirectPreviewParser.pickLargestJpeg(DirectPreviewParser.findEmbeddedJpegs(head), Long.MAX_VALUE)
                if (pick != null) {
                    val len = pick.last - pick.first + 1
                    val bytes = if (pick.last < head.size) {
                        head.copyOfRange(pick.first.toInt(), (pick.last + 1).toInt())
                    } else if (len in 1..DirectPreviewParser.MAX_EMBEDDED_BYTES) {
                        readStream(uri, pick.first, len.toInt())
                    } else null
                    val jpeg = bytes?.let { extractJpeg(it) ?: it.takeIf { b -> isJpegBytes(b) } }
                    if (jpeg != null) {
                        val jpegExif = if (ExifReader.hasExif(jpeg)) ExifReader.read(jpeg).takeIf { it != PhotoExif() } else null
                        val orientation = if (jpegExif != null) jpegExif.orientation else (rawExif?.orientation ?: 1)
                        val bmp = ThumbnailStore.decodeSampled(jpeg, maxDim, orientation)
                        if (bmp != null) {
                            var exif = jpegExif?.withFallback(rawExif) ?: rawExif
                            if (exif?.pixelWidth == null) {
                                jpegDimensions(jpeg)?.let { (w, h) -> exif = (exif ?: PhotoExif()).copy(pixelWidth = w, pixelHeight = h) }
                            }
                            return@withContext LocalImagePreview(bmp, exif)
                        }
                    }
                }
            }
        }
        val head = readStream(uri, 0, 128 * 1024)
        val exif = head?.let { ExifReader.read(it) }?.takeIf { it != PhotoExif() }
        val orientation = exif?.orientation ?: 1
        // ImageDecoder applies EXIF orientation and decodes straight to the target size in native code: no
        // power-of-two intermediate bitmap, no createScaledBitmap copy and no rotate copy (much less GC churn
        // for 24 MP originals right after the shared-element transition).
        val decoded = decodeScaled(uri, maxDim)
            ?: ThumbnailStore.decodeSampled({ runCatching { resolver.openInputStream(uri) }.getOrNull() }, maxDim, orientation)
            ?: runCatching { resolver.loadThumbnail(uri, Size(maxDim, maxDim), null).asImageBitmap() }.getOrNull()
        decoded?.let { LocalImagePreview(it, exif) }
    }

    private fun decodeScaled(uri: Uri, maxDim: Int): ImageBitmap? = runCatching {
        val source = ImageDecoder.createSource(resolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val longSide = maxOf(w, h)
            if (longSide > maxDim) {
                val scale = maxDim.toFloat() / longSide
                decoder.setTargetSize(
                    (w * scale).roundToInt().coerceAtLeast(1),
                    (h * scale).roundToInt().coerceAtLeast(1),
                )
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            // Truncated/corrupt files fail here and fall through to the BitmapFactory path instead of showing half an image.
            decoder.setOnPartialImageListener { false }
        }.asImageBitmap()
    }.getOrNull()

    /**
     * Full-fidelity decode for zoomed viewing: decodes the original at full resolution when the heap budget
     * allows (largest practical size otherwise), EXIF orientation applied. RAW uses the largest embedded JPEG.
     * Returns null when the source cannot meaningfully beat [minLongSide] or memory is tight.
     */
    suspend fun loadHdImage(uri: Uri, isRaw: Boolean, orientation: Int, minLongSide: Int): ImageBitmap? {
        if (isRaw) {
            val head = withContext(Dispatchers.IO) { readStream(uri, 0, DirectPreviewParser.PREVIEW_HEAD_BYTES) } ?: return null
            val pick = DirectPreviewParser.pickLargestJpeg(DirectPreviewParser.findEmbeddedJpegs(head), Long.MAX_VALUE) ?: return null
            val len = pick.last - pick.first + 1
            if (len <= 0 || len > DirectPreviewParser.MAX_EMBEDDED_BYTES) return null
            val bytes = withContext(Dispatchers.IO) {
                if (pick.last < head.size) head.copyOfRange(pick.first.toInt(), (pick.last + 1).toInt())
                else readStream(uri, pick.first, len.toInt())
            } ?: return null
            val jpeg = extractJpeg(bytes) ?: bytes.takeIf { b -> isJpegBytes(b) } ?: return null
            return withContext(Dispatchers.Default) { ThumbnailStore.decodeHighRes(jpeg, orientation, minLongSide) }
        }
        return withContext(Dispatchers.Default) {
            ThumbnailStore.decodeHighRes({ runCatching { resolver.openInputStream(uri) }.getOrNull() }, orientation, minLongSide)
        }
    }

    private fun embeddedOrientation(jpeg: ByteArray, nefHead: ByteArray): Int =
        if (ExifReader.hasExif(jpeg)) ExifReader.orientation(jpeg) else ExifReader.orientation(nefHead)

    private fun isJpegBytes(bytes: ByteArray): Boolean =
        bytes.size >= 4 && (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xD8

    private fun readStream(uri: Uri, offset: Long, length: Int): ByteArray? {
        val input = runCatching { resolver.openInputStream(uri) }.getOrNull() ?: return null
        return input.use { stream ->
            var skipped = 0L
            while (skipped < offset) {
                val n = stream.skip(offset - skipped)
                if (n <= 0) {
                    if (stream.read() < 0) return@use null
                    skipped++
                } else skipped += n
            }
            val out = ByteArray(length)
            var read = 0
            while (read < length) {
                val n = stream.read(out, read, length - read)
                if (n < 0) break
                read += n
            }
            if (read <= 0) null else out.copyOf(read)
        }
    }
}

/** Resumable temp file (.part) backed download sink; publishing copies the file into MediaStore. */
class AndroidDownloadSink(
    private val tempFile: File,
    private val repository: LocalGalleryRepository,
) : DownloadSink {
    private val raf = RandomAccessFile(tempFile, "rw")

    override val existingBytes: Long get() = raf.length()
    override fun length(): Long = raf.length()
    override fun append(buffer: ByteArray, offset: Int, length: Int) {
        raf.seek(raf.length())
        raf.write(buffer, offset, length)
    }
    override fun truncate(length: Long) {
        raf.setLength(length)
    }

    override suspend fun publish(media: CameraMedia): PublishedFile? {
        runCatching { raf.fd.sync() }
        val local = repository.publish(tempFile, media) ?: return null
        return PublishedFile(local.uri.toString(), local.id)
    }

    override fun discard() {
        runCatching { raf.close() }
        runCatching { tempFile.delete() }
    }

    override fun close() {
        runCatching { raf.close() }
    }
}

class AndroidDownloadSinkFactory(
    context: Context,
    private val repository: LocalGalleryRepository,
) : DownloadSinkFactory {
    private val dir = File(context.filesDir, "pending")
    private val pruned = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun partFile(cameraKey: String, media: CameraMedia): File {
        val cam = cameraKey.filter { it.isLetterOrDigit() }.take(32).ifBlank { "cam" }
        val safe = media.fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        // cameraKey + size isolate temp files so another camera reusing a handle/number can never resume stale bytes.
        return File(dir, "${cam}_${media.handle}_${media.size}_$safe.part")
    }

    override fun open(cameraKey: String, media: CameraMedia): DownloadSink {
        // Directory creation and stale-part pruning run on the transfer worker (never on the main thread at launch).
        dir.mkdirs()
        if (pruned.compareAndSet(false, true)) pruneOldPartFiles()
        return AndroidDownloadSink(partFile(cameraKey, media), repository)
    }

    override fun deletePartial(cameraKey: String, media: CameraMedia) {
        runCatching { partFile(cameraKey, media).delete() }
    }

    private fun pruneOldPartFiles() {
        val cutoff = System.currentTimeMillis() - 14L * 24 * 60 * 60 * 1000
        runCatching {
            dir.listFiles()?.filter { it.isFile && it.name.endsWith(".part") && it.lastModified() < cutoff }?.forEach { it.delete() }
        }
    }
}
