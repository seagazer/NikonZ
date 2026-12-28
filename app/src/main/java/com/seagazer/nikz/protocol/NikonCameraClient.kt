package com.seagazer.nikz.protocol

import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * High-level Nikon camera operations on top of a [PtpTransport] (PTP/IP or PTP/USB):
 * standard object model (GetObjectInfo / 0x9805 bulk metadata / 0x100A / 0x90C4)
 * plus the vendor direct-read path used when the camera locks standard ops
 * (0x9434 bulk metadata, 0x9421 size, 0x9431 ranged reads, 0x9530 generated preview).
 */
class NikonCameraClient(
    val transport: PtpTransport,
    private val log: (String) -> Unit = {},
) {
    companion object {
        const val MAX_METADATA_BYTES = 64L * 1024 * 1024
        const val MAX_MEDIA_BYTES = 8L * 1024 * 1024 * 1024
        const val MAX_PREVIEW_BYTES = 12L * 1024 * 1024
        private const val HANDLE_PAGE_BYTES = 32L * 1024 * 1024
        private const val PARTIAL_IMAGE_CHUNK = 10_240
        private const val PARTIAL_IMAGE_MAX = 32L * 1024 * 1024
        private const val MAX_EXPANDED_DIRS = 128
        private const val MAX_OBJECTS = 20_000

        fun randomSessionId(): Int {
            var v = java.security.SecureRandom().nextInt() and 0x7FFFFFFF
            if (v == 0) v = 1
            return v
        }

        private const val ORIENTATION_PREFIX_BYTES = 32 * 1024

        val mediaComparator: Comparator<CameraMedia> = compareByDescending<CameraMedia> { it.captureTimeMillis ?: Long.MIN_VALUE }
            .thenByDescending { it.handle }
    }

    var deviceInfo: CameraDeviceInfo? = null
        private set
    var mode: AccessMode = AccessMode.UNKNOWN
        private set
    var listingNotes: List<String> = emptyList()
        private set

    /** Reconnect path: restore the mode detected on the previous session when listing is skipped for speed. */
    fun restoreMode(previous: AccessMode) {
        if (mode == AccessMode.UNKNOWN) mode = previous
    }

    private val headCache = object : LinkedHashMap<Long, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean = size > 32
    }
    private val viewerHeadCache = object : LinkedHashMap<Long, ByteArray>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean = size > 4
    }
    @Volatile private var partialImageState: Boolean? = null

    val cameraName: String get() = transport.cameraName
    val displayName: String
        get() = deviceInfo?.displayModel?.takeIf { it.isNotBlank() } ?: cameraName

    fun supportsOp(opcode: Int): Boolean = deviceInfo?.operations?.contains(opcode) ?: false
    fun hasKnownOperations(): Boolean = !deviceInfo?.operations.isNullOrEmpty()

    // ---------------------------------------------------------------- device info / pairing

    fun loadDeviceInfo(): CameraDeviceInfo? {
        val (res, data) = dataInBytes(PtpOp.GET_DEVICE_INFO, emptyList(), 8L * 1024 * 1024)
        if (!res.isOk) return null
        val info = parseDeviceInfo(data)
        if (info != null) deviceInfo = info
        return info
    }

    /** Sends 0x952B host-registration prepare. Must be called right after opening a fresh session. */
    fun probePairing(): PairingProbe {
        val (res, data) = dataInBytes(PtpOp.NIKON_HOST_REG_PREPARE, emptyList(), 1024L * 1024)
        if (!res.isOk) return PairingProbe(false, null, res.code)
        val digits = decodePairingDigits(data)
        val prompt = if (digits != null) {
            PairingPrompt.EnterCode(digits)
        } else {
            PairingPrompt.CameraConfirm(decodePairingText(data))
        }
        log("配对准备完成：${if (digits != null) "数字验证码" else "相机确认"}（${data.size} 字节）")
        return PairingProbe(true, prompt, res.code)
    }

    /** Sends 0x935A with parameter 0x2001. Returns the raw PTP response code. */
    fun confirmPairing(): Int = transport.command(PtpOp.NIKON_HOST_REG_CONFIRM, listOf(PtpRc.OK.toLong())).code

    // ---------------------------------------------------------------- media listing

    fun listMedia(): MediaListing {
        val storageIds = try {
            getStorageIds()
        } catch (e: PtpLinkException) {
            throw e
        } catch (e: PtpTimeoutException) {
            throw e
        } catch (_: PtpException) {
            emptyList()
        }
        val fetch = fetchObjectHandles(storageIds)
        val handles = fetch.handles
        if (handles.isEmpty()) {
            if (fetch.errorCode == PtpRc.STORE_NOT_AVAILABLE) {
                throw CameraAccessException(fetch.errorCode, "相机存储卡不可用：请检查是否已插入存储卡，或存储卡是否正在初始化。")
            }
            if (fetch.errorCode == PtpRc.ACCESS_DENIED) {
                throw CameraAccessException(fetch.errorCode, "相机拒绝了访问：当前连接可能需要先完成主机配对。")
            }
            listingNotes = listOf("未读到对象句柄（0x%04X）".format(fetch.errorCode))
            return MediaListing(AccessMode.UNKNOWN, emptyList(), notes = listingNotes)
        }
        log("对象句柄 ${handles.size} 个，存储卡 ${storageIds.size} 张")

        val standard = tryBuildStandard(storageIds, handles)
        if (standard != null && (standard.readAny || standard.items.isNotEmpty())) {
            mode = AccessMode.STANDARD
            listingNotes = standard.notes
            return MediaListing(AccessMode.STANDARD, standard.items, standard.bulk, standard.notes)
        }

        val direct = tryBuildDirect(storageIds, handles)
        if (direct != null) {
            mode = AccessMode.DIRECT
            listingNotes = direct.notes
            return MediaListing(AccessMode.DIRECT, direct.items, direct.bulk, direct.notes)
        }

        val code = standard?.lastError?.takeIf { it != 0 } ?: fetch.errorCode.takeIf { it != 0 } ?: PtpRc.ACCESS_DENIED
        val message = when (code) {
            PtpRc.ACCESS_DENIED -> "相机拒绝了媒体访问（0x200F）。请确认相机处于等待连接画面且连接正常；若相机要求主机配对，请按弹窗完成配对。"
            PtpRc.OPERATION_NOT_SUPPORTED -> "当前相机连接模式不支持读取媒体（0x2005）。请重新进入相机的 Wi-Fi 连接等待画面，或改用「连接到计算机 / 连接到 PC」模式后重试。"
            else -> "无法读取相机媒体：${PtpRc.describe(code)}"
        }
        throw CameraAccessException(code, message)
    }

    private data class HandleFetch(val handles: List<Long>, val errorCode: Int)

    private fun fetchObjectHandles(storageIds: List<Long>): HandleFetch {
        val candidates = ArrayList<Triple<Long, Long, Long>>()
        for (sid in storageIds) {
            candidates.add(Triple(sid, 0L, 0L))
            candidates.add(Triple(sid, 0L, 0xFFFFFFFFL))
        }
        candidates.add(Triple(0xFFFFFFFFL, 0L, 0L))
        candidates.add(Triple(0xFFFFFFFFL, 0L, 0xFFFFFFFFL))
        candidates.add(Triple(0L, 0L, 0L))
        var error = 0
        var okEmpty = false
        for ((sid, fmt, assoc) in candidates) {
            val (res, data) = dataInBytes(PtpOp.GET_OBJECT_HANDLES, listOf(sid, fmt, assoc), HANDLE_PAGE_BYTES, 15_000)
            if (res.isOk) {
                val list = runCatching { readU32Array(data) }.getOrDefault(emptyList())
                if (list.isNotEmpty()) return HandleFetch(list.distinct(), PtpRc.OK)
                okEmpty = true
            } else {
                if (res.code == PtpRc.STORE_NOT_AVAILABLE) return HandleFetch(emptyList(), res.code)
                if (error == 0 || res.code == PtpRc.ACCESS_DENIED) error = res.code
            }
        }
        return HandleFetch(emptyList(), if (okEmpty) PtpRc.OK else error)
    }

    private fun getStorageIds(): List<Long> {
        val (res, data) = dataInBytes(PtpOp.GET_STORAGE_IDS, emptyList(), 1024L * 1024)
        if (!res.isOk || data.size < 4) return emptyList()
        return runCatching { readU32Array(data) }.getOrDefault(emptyList())
    }

    private data class RawObject(
        val handle: Long,
        val storageId: Long,
        val formatCode: Int,
        val isAssociation: Boolean,
        val size: Long,
        val fileName: String,
        val captureTimeMillis: Long?,
        val width: Int,
        val height: Int,
        val protectionStatus: Int,
        val directPlaceholder: Boolean = false,
    )

    private data class StandardBuild(
        val items: List<CameraMedia>,
        val bulk: Boolean,
        val readAny: Boolean,
        val notes: List<String>,
        val lastError: Int,
    )

    private data class DirectBuild(
        val items: List<CameraMedia>,
        val bulk: Boolean,
        val notes: List<String>,
    )

    private fun tryBuildStandard(storageIds: List<Long>, handles: List<Long>): StandardBuild? {
        val bulkProps = tryBulkProps(handles)
        val bulkByHandle = bulkProps?.associateBy { it.handle }
        var bulkHits = 0
        var infoOk = 0
        var accessFailures = 0
        var otherInfoFailures = 0
        var lastError = 0
        val defaultStorage = storageIds.firstOrNull() ?: 0L
        val objects = LinkedHashMap<Long, RawObject>()
        val queued = HashSet<Long>(handles)
        val pending = ArrayDeque<Long>()
        pending.addAll(handles)
        var expandedDirs = 0

        while (pending.isNotEmpty() && objects.size < MAX_OBJECTS) {
            val handle = pending.removeFirst()
            if (objects.containsKey(handle)) continue
            val bp = bulkByHandle?.get(handle)
            if (bp != null && (bp.formatCode != null || !bp.fileName.isNullOrBlank())) {
                val raw = rawFromProps(handle, bp, defaultStorage)
                objects[handle] = raw
                bulkHits++
                if (raw.isAssociation) expandAssociation(raw.storageId, handle, objects, queued, pending, ++expandedDirs)
                continue
            }

            if (bulkHits == 0 && accessFailures >= 2) return StandardBuild(emptyList(), false, false, emptyList(), lastError)
            val (res, data) = dataInBytes(PtpOp.GET_OBJECT_INFO, listOf(handle), 2L * 1024 * 1024, 8_000)
            if (!res.isOk) {
                lastError = if (lastError == 0) res.code else lastError
                if (res.code == PtpRc.ACCESS_DENIED || res.code == PtpRc.OPERATION_NOT_SUPPORTED) {
                    accessFailures++
                    if (bulkHits == 0 && accessFailures >= 2) {
                        return StandardBuild(emptyList(), false, false, emptyList(), res.code)
                    }
                } else {
                    otherInfoFailures++
                }
                if (bulkHits == 0 && infoOk == 0 && accessFailures + otherInfoFailures >= 6) {
                    return StandardBuild(emptyList(), false, false, emptyList(), lastError)
                }
                continue
            }
            val info = parseObjectInfo(data)
            if (info == null) {
                otherInfoFailures++
                if (bulkHits == 0 && infoOk == 0 && accessFailures + otherInfoFailures >= 6) {
                    return StandardBuild(emptyList(), false, false, emptyList(), lastError)
                }
                continue
            }
            infoOk++
            val normalizedFormat = if (info.formatCode == 0) guessFormatFromName(info.filename) else info.formatCode
            val raw = RawObject(
                handle = handle,
                storageId = if (info.storageId != 0L) info.storageId else defaultStorage,
                formatCode = normalizedFormat,
                isAssociation = info.isAssociation,
                size = info.compressedSize,
                fileName = info.filename.ifBlank { fallbackName(handle, normalizedFormat) },
                captureTimeMillis = parsePtpDate(info.captureDateRaw) ?: parsePtpDate(info.modificationDateRaw),
                width = info.imageWidth.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                height = info.imageHeight.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                protectionStatus = info.protectionStatus,
            )
            objects[handle] = raw
            if (raw.isAssociation) {
                val sid = if (info.storageId != 0L) info.storageId else defaultStorage
                expandAssociation(sid, handle, objects, queued, pending, ++expandedDirs)
            }
        }

        val readAny = infoOk > 0 || bulkHits > 0
        if (!readAny) return null
        val items = objects.values
            .filter { !it.isAssociation }
            .mapNotNull { rawToMedia(it) }
            .sortedWith(mediaComparator)
        val notes = ArrayList<String>()
        notes.add("standard info=$infoOk bulk=$bulkHits handles=${objects.size}")
        if (bulkHits > 0 && infoOk + bulkHits < handles.size) {
            notes.add("部分文件信息未读取：${infoOk + bulkHits}/${handles.size}")
        }
        return StandardBuild(items, bulkHits > 0, true, notes, lastError)
    }

    private fun expandAssociation(
        storageId: Long,
        assocHandle: Long,
        objects: MutableMap<Long, RawObject>,
        queued: MutableSet<Long>,
        pending: ArrayDeque<Long>,
        expandedCount: Int,
    ) {
        if (expandedCount > MAX_EXPANDED_DIRS) return
        val (res, data) = dataInBytes(PtpOp.GET_OBJECT_HANDLES, listOf(storageId, 0L, assocHandle), HANDLE_PAGE_BYTES, 8_000)
        if (!res.isOk || data.size < 4) return
        val children = runCatching { readU32Array(data) }.getOrDefault(emptyList())
        for (child in children) {
            if (!objects.containsKey(child) && queued.add(child)) pending.add(child)
        }
    }

    private fun tryBulkProps(handles: List<Long>): List<MtpProps>? {
        val (res, data) = dataInBytes(
            PtpOp.MTP_GET_OBJECT_PROP_LIST,
            listOf(0xFFFFFFFFL, 0L, 0xFFFFFFFFL, 0L, 0L),
            MAX_METADATA_BYTES,
            15_000,
        )
        if (!res.isOk || data.isEmpty()) return null
        val parsed = MtpPropListParser.parse(data, handles.toSet()) ?: return null
        return parsed.takeIf { it.isNotEmpty() }
    }

    private fun rawFromProps(handle: Long, p: MtpProps, defaultStorage: Long): RawObject {
        val name = p.fileName?.takeIf { it.isNotBlank() } ?: ""
        val fmt = p.formatCode ?: guessFormatFromName(name)
        val association = fmt == 0 && name.isBlank() ||
            PtpFormat.isAssociation(fmt)
        return RawObject(
            handle = handle,
            storageId = p.storageId ?: defaultStorage,
            formatCode = fmt,
            isAssociation = association,
            size = p.size ?: 0L,
            fileName = name.ifBlank { fallbackName(handle, fmt) },
            captureTimeMillis = parsePtpDate(p.dateCreated) ?: parsePtpDate(p.dateModified),
            width = 0,
            height = 0,
            protectionStatus = p.protectionStatus ?: 0,
        )
    }

    private fun rawToMedia(raw: RawObject): CameraMedia? {
        val kind = mediaKindFor(raw.fileName, raw.formatCode)
        if (kind == MediaKind.OTHER) return null
        return CameraMedia(
            handle = raw.handle,
            storageId = raw.storageId,
            fileName = raw.fileName,
            size = raw.size,
            formatCode = raw.formatCode,
            kind = kind,
            captureTimeMillis = raw.captureTimeMillis,
            width = raw.width,
            height = raw.height,
            protectionStatus = raw.protectionStatus,
            directPlaceholder = raw.directPlaceholder,
        )
    }

    private fun guessFormatFromName(name: String): Int = when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "jpg", "jpeg" -> PtpFormat.JPEG
        "nef", "nrw" -> PtpFormat.NEF
        "mov" -> PtpFormat.MOV
        "mp4" -> PtpFormat.MP4
        "heic", "heif" -> PtpFormat.HEIF
        else -> 0
    }

    private fun fallbackName(handle: Long, formatCode: Int): String {
        val ext = when (mediaKindFor("", formatCode)) {
            MediaKind.RAW -> "NEF"
            MediaKind.VIDEO -> if (formatCode == PtpFormat.MP4) "MP4" else "MOV"
            MediaKind.PHOTO -> if (formatCode == PtpFormat.HEIF) "HEIC" else "JPG"
            MediaKind.OTHER -> "BIN"
        }
        return String.format(Locale.ROOT, "OBJ_%04X.%s", handle and 0xFFFF, ext)
    }

    private fun tryBuildDirect(storageIds: List<Long>, handles: List<Long>): DirectBuild? {
        val mediaHandles = handles.filter { DirectHandles.kindFor(it) != null }
        if (mediaHandles.isEmpty()) {
            return DirectBuild(emptyList(), false, listOf("仅返回目录/未知句柄（${handles.size} 个）"))
        }
        // Probe 0x9431 on up to two media-like handles before trusting the direct path.
        var probeOk = false
        for (sample in mediaHandles.take(2)) {
            val (res, data) = dataInBytes(
                PtpOp.NIKON_GET_PARTIAL_OBJECT_EX,
                listOf(sample, 0L, 0L, 4096L, 0L),
                4096L + 64,
                8_000,
            )
            if (res.isOk && data.isNotEmpty()) {
                probeOk = true
                break
            }
            if (res.code != PtpRc.INVALID_OBJECT_HANDLE) break
        }
        if (!probeOk) return null

        val meta = HashMap<Long, DirectMetaEntry>()
        var metaCallsOk = 0
        val ids = storageIds.ifEmpty { listOf(0xFFFFFFFFL) }
        for (sid in ids) {
            val (res, data) = dataInBytes(PtpOp.NIKON_GET_OBJECTS_METADATA, listOf(sid, 0L, 0L), MAX_METADATA_BYTES, 15_000)
            if (res.isOk) {
                val parsed = parseObjectsMetaData(data) ?: continue
                metaCallsOk++
                val mediaSet = mediaHandles.toHashSet()
                for (entry in parsed) if (entry.handle in mediaSet) meta[entry.handle] = entry
            }
        }

        val items = ArrayList<CameraMedia>()
        var missingSize = 0
        for (handle in mediaHandles) {
            val kind = DirectHandles.kindFor(handle) ?: continue
            val entry = meta[handle]
            val size = when {
                entry != null && entry.size > 0 -> entry.size
                else -> getObjectSize(handle) ?: 0L
            }
            if (size <= 0) {
                missingSize++
                continue
            }
            items.add(
                CameraMedia(
                    handle = handle,
                    storageId = storageIds.firstOrNull() ?: 0L,
                    fileName = DirectHandles.placeholderName(handle),
                    size = size,
                    formatCode = DirectHandles.formatFor(handle),
                    kind = kind,
                    captureTimeMillis = entry?.captureTimeMillis,
                    directPlaceholder = true,
                )
            )
        }
        val notes = ArrayList<String>()
        notes.add("direct media=${items.size} handles=${handles.size} meta=$metaCallsOk")
        if (missingSize > 0) notes.add("有 $missingSize 个对象未取得大小")
        return DirectBuild(items.sortedWith(mediaComparator), metaCallsOk > 0, notes)
    }

    fun getObjectSize(handle: Long): Long? {
        val (res, data) = dataInBytes(PtpOp.NIKON_GET_OBJECT_SIZE, listOf(handle), 64, 8_000)
        if (!res.isOk || data.size < 8) return null
        return runCatching { Le.i64(data, 0) }.getOrNull()?.takeIf { it > 0 }
    }

    // ---------------------------------------------------------------- thumbnails / previews

    fun getThumbnail(media: CameraMedia): ByteArray? =
        if (mode == AccessMode.DIRECT) directThumbnail(media) else standardThumbnail(media)

    fun getPreview(media: CameraMedia): ByteArray? =
        if (mode == AccessMode.DIRECT) directPreview(media) else standardPreview(media)

    // ---------------------------------------------------------------- on-demand reading (viewer / EXIF)

    fun readPrefix(media: CameraMedia, length: Int): ByteArray? {
        val size = media.size
        val len = if (size > 0) minOf(length.toLong(), size).toInt() else length
        if (len <= 0) return null
        return readRange(media, 0L, len)
    }

    /**
     * Reads (and caches per handle) the leading [headBytes] of an object for viewer preview/EXIF parsing.
     * A larger request re-reads when the cached prefix is shorter.
     */
    fun readPreviewHead(media: CameraMedia, headBytes: Int = DirectPreviewParser.PREVIEW_HEAD_BYTES): ByteArray? {
        val want = if (media.size > 0) minOf(headBytes.toLong(), media.size).toInt() else headBytes
        if (want <= 0) return null
        synchronized(viewerHeadCache) { viewerHeadCache[media.handle]?.takeIf { it.size >= want }?.let { return it } }
        val data = readRange(media, 0L, want, 15_000) ?: return null
        synchronized(viewerHeadCache) { viewerHeadCache[media.handle] = data }
        return data
    }

    fun readRange(media: CameraMedia, offset: Long, length: Int, timeoutMs: Int = 15_000): ByteArray? {
        val out = ByteArrayOutputStream(bufferHint(length))
        var res = readRangeInto(media, offset, length, timeoutMs) { b, o, l -> out.write(b, o, l) }
        if (!res.isOk || out.size() == 0) {
            if (mode != AccessMode.DIRECT) {
                out.reset()
                res = fetchNikonPartialEx(media.handle, offset, length, timeoutMs) { b, o, l -> out.write(b, o, l) }
            }
        }
        if (!res.isOk || out.size() == 0) return null
        return out.toByteArray()
    }

    /** Like [readRange] but reports streamed progress (0..1) once per ~2% step. */
    fun readRangeWithProgress(
        media: CameraMedia,
        offset: Long,
        length: Int,
        timeoutMs: Int = 20_000,
        onProgress: (Float) -> Unit,
    ): ByteArray? {
        if (offset < 0 || length <= 0) return null
        val out = ByteArrayOutputStream(bufferHint(length))
        var lastStep = -1
        val sink: (ByteArray, Int, Int) -> Unit = { b, o, l ->
            out.write(b, o, l)
            val step = (out.size().toFloat() / length * 50).toInt()
            if (step != lastStep) {
                lastStep = step
                onProgress((out.size().toFloat() / length).coerceIn(0f, 1f))
            }
        }
        var res = readRangeInto(media, offset, length, timeoutMs, sink)
        if (!res.isOk || out.size() == 0) {
            if (mode != AccessMode.DIRECT) {
                out.reset()
                lastStep = -1
                res = fetchNikonPartialEx(media.handle, offset, length, timeoutMs, sink)
            }
        }
        if (!res.isOk || out.size() == 0) return null
        onProgress(1f)
        return out.toByteArray()
    }

    fun readRangeInto(
        media: CameraMedia,
        offset: Long,
        length: Int,
        timeoutMs: Int = 30_000,
        onData: (ByteArray, Int, Int) -> Unit,
    ): PtpDataResult = if (mode == AccessMode.DIRECT) {
        fetchNikonPartialEx(media.handle, offset, length, timeoutMs, onData)
    } else {
        fetchPartialObject(media.handle, offset, length, timeoutMs, onData)
    }

    /** EXIF orientation (1..8) of the original object; needs only a small header prefix. Null when unavailable. */
    fun getOrientation(media: CameraMedia): Int? {
        if (media.kind == MediaKind.VIDEO || media.kind == MediaKind.OTHER) return 1
        val head = readPrefix(media, ORIENTATION_PREFIX_BYTES) ?: return null
        return ExifReader.orientation(head)
    }

    private fun standardThumbnail(media: CameraMedia): ByteArray? {
        val large = tryNikonLargeThumb(media.handle)
        if (large != null) return large
        return fastThumb(media.handle)
    }

    private fun standardPreview(media: CameraMedia): ByteArray? {
        val large = tryNikonLargeThumb(media.handle)
        if (large != null) return large
        val thumb = fastThumb(media.handle)
        if (thumb != null) return thumb
        return directPartialImage(media.handle)
    }

    private fun tryNikonLargeThumb(handle: Long): ByteArray? {
        // Only skip when a non-restricted capability list explicitly omits 0x90C4.
        val ops = deviceInfo?.operations.orEmpty()
        if (ops.isNotEmpty() && ops.size > 16 && !ops.contains(PtpOp.NIKON_GET_LARGE_THUMB)) return null
        val (res, data) = dataInBytes(PtpOp.NIKON_GET_LARGE_THUMB, listOf(handle), MAX_PREVIEW_BYTES, 8_000)
        if (!res.isOk || data.isEmpty()) return null
        return extractJpeg(data) ?: data.takeIf { isJpeg(it) }
    }

    private fun fastThumb(handle: Long): ByteArray? {
        val (res, data) = dataInBytes(PtpOp.GET_THUMB, listOf(handle), 8L * 1024 * 1024, 6_000)
        if (!res.isOk || data.isEmpty()) return null
        return extractJpeg(data) ?: data.takeIf { isJpeg(it) }
    }

    private fun directThumbnail(media: CameraMedia): ByteArray? {
        val head = directHead(media.handle, media.size)
        if (head != null) {
            val ranges = DirectPreviewParser.findEmbeddedJpegs(head)
            val pick = DirectPreviewParser.pickGridJpeg(ranges, media.size)
            if (pick != null) {
                val jpeg = readEmbeddedRange(media.handle, pick, head)
                if (jpeg != null) return jpeg
            }
            if (media.size <= head.size) {
                extractJpeg(head)?.let { return it }
            }
        }
        return directPartialImage(media.handle)
    }

    private fun directPreview(media: CameraMedia): ByteArray? {
        val head = directHead(media.handle, media.size)
        if (head != null) {
            val ranges = DirectPreviewParser.findEmbeddedJpegs(head)
            val pick = DirectPreviewParser.pickLargestJpeg(ranges, media.size)
            if (pick != null) {
                readEmbeddedRange(media.handle, pick, head)?.let { return it }
            }
            if (media.size <= head.size) {
                extractJpeg(head)?.let { return it }
            }
        }
        return directPartialImage(media.handle) ?: directThumbnail(media)
    }

    private fun directHead(handle: Long, size: Long): ByteArray? {
        synchronized(headCache) { headCache[handle] }?.let { return it }
        val len = if (size > 0) minOf(size, DirectPreviewParser.HEAD_BYTES.toLong()).toInt() else DirectPreviewParser.HEAD_BYTES
        val (res, data) = dataInBytes(
            PtpOp.NIKON_GET_PARTIAL_OBJECT_EX,
            listOf(handle, 0L, 0L, len.toLong(), 0L),
            len.toLong() + 64,
            10_000,
        )
        if (!res.isOk || data.isEmpty()) return null
        synchronized(headCache) { headCache[handle] = data }
        return data
    }

    private fun readEmbeddedRange(handle: Long, range: LongRange, head: ByteArray): ByteArray? {
        val len = range.last - range.first + 1
        if (len <= 0 || len > DirectPreviewParser.MAX_EMBEDDED_BYTES) return null
        val bytes: ByteArray? = if (range.last < head.size) {
            head.copyOfRange(range.first.toInt(), (range.last + 1).toInt())
        } else {
            val (res, data) = dataInBytes(
                PtpOp.NIKON_GET_PARTIAL_OBJECT_EX,
                listOf(handle, range.first, range.first ushr 32, len, len ushr 32),
                len + 64,
                10_000,
            )
            if (res.isOk) data else null
        }
        if (bytes == null) return null
        return extractJpeg(bytes) ?: bytes.takeIf { isJpeg(it) }
    }

    private fun directPartialImage(handle: Long): ByteArray? {
        if (partialImageState == false) return null
        for (type in listOf(0L, 1L)) {
            val out = ByteArrayOutputStream(64 * 1024)
            var total = -1L
            var failed = false
            while (total < 0 || out.size() < total) {
                val (res, data) = dataInBytes(
                    PtpOp.NIKON_GET_PARTIAL_IMAGE,
                    listOf(handle, type, out.size().toLong(), PARTIAL_IMAGE_CHUNK.toLong()),
                    1024L * 1024,
                    8_000,
                )
                if (!res.isOk || data.isEmpty()) {
                    failed = true
                    break
                }
                if (total < 0) {
                    total = res.params.getOrNull(1)?.takeIf { it in 1..PARTIAL_IMAGE_MAX } ?: run {
                        failed = true
                        -1L
                    }
                    if (failed) break
                }
                if (out.size() + data.size > PARTIAL_IMAGE_MAX) {
                    failed = true
                    break
                }
                out.write(data)
            }
            if (!failed) {
                val jpeg = extractJpeg(out.toByteArray())
                if (jpeg != null) {
                    partialImageState = true
                    return jpeg
                }
            }
        }
        partialImageState = false
        return null
    }

    // ---------------------------------------------------------------- downloads

    fun fetchWholeObject(handle: Long, timeoutMs: Int = 30_000, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
        transport.dataIn(PtpOp.GET_OBJECT, listOf(handle), MAX_MEDIA_BYTES, timeoutMs, onData)

    fun fetchPartialObject(handle: Long, offset: Long, length: Int, timeoutMs: Int = 30_000, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
        transport.dataIn(
            PtpOp.GET_PARTIAL_OBJECT,
            listOf(handle, offset and 0xFFFFFFFFL, length.toLong() and 0xFFFFFFFFL),
            length.toLong(),
            timeoutMs,
            onData,
        )

    fun fetchNikonPartialEx(handle: Long, offset: Long, length: Int, timeoutMs: Int = 30_000, onData: (ByteArray, Int, Int) -> Unit): PtpDataResult =
        transport.dataIn(
            PtpOp.NIKON_GET_PARTIAL_OBJECT_EX,
            listOf(handle, offset and 0xFFFFFFFFL, (offset ushr 32) and 0xFFFFFFFFL, length.toLong() and 0xFFFFFFFFL, (length.toLong() ushr 32) and 0xFFFFFFFFL),
            length.toLong(),
            timeoutMs,
            onData,
        )

    // ---------------------------------------------------------------- remote control

    /** GetDevicePropDesc (0x1014) parsed into a [DevicePropDesc]; null when unsupported or unparsable. */
    fun getDevicePropDesc(code: Int): DevicePropDesc? {
        val (res, data) = dataInBytes(PtpOp.GET_DEVICE_PROP_DESC, listOf(code.toLong()), 64L * 1024, 8_000)
        if (!res.isOk || data.isEmpty()) return null
        return DevicePropDesc.parse(code, data)
    }

    /** GetDevicePropValue (0x1015) raw little-endian scalar bytes; null when unsupported. */
    fun getDevicePropValue(code: Int): ByteArray? {
        val (res, data) = dataInBytes(PtpOp.GET_DEVICE_PROP_VALUE, listOf(code.toLong()), 64L * 1024, 8_000)
        return if (res.isOk) data else null
    }

    /** SetDevicePropValue (0x1016) over a data-out transaction (PTP/IP DataPhase=Out or PTP/USB Data container). */
    fun setDevicePropValue(code: Int, value: ByteArray, timeoutMs: Int = 8_000): PtpResponse =
        transport.dataOut(PtpOp.SET_DEVICE_PROP_VALUE, listOf(code.toLong()), value, timeoutMs)

    fun startLiveView(): PtpResponse =
        transport.command(PtpOp.NIKON_START_LIVE_VIEW, emptyList(), 8_000)

    fun endLiveView(): PtpResponse =
        transport.command(PtpOp.NIKON_END_LIVE_VIEW, emptyList(), 5_000)

    fun getLiveViewImage(maxBytes: Long = 8L * 1024 * 1024, timeoutMs: Int = 6_000): Pair<PtpDataResult, ByteArray> =
        dataInBytes(PtpOp.NIKON_GET_LIVE_VIEW_IMAGE, emptyList(), maxBytes, timeoutMs)

    fun afDrive(timeoutMs: Int = 15_000): PtpResponse =
        transport.command(PtpOp.NIKON_AF_DRIVE, emptyList(), timeoutMs)

    fun afDriveCancel(): PtpResponse =
        transport.command(PtpOp.NIKON_AF_DRIVE_CANCEL, emptyList(), 5_000)

    /** ChangeAfArea (0x9205): [x], [y] in the live-view whole coordinate domain. */
    fun changeAfArea(x: Int, y: Int): PtpResponse =
        transport.command(PtpOp.NIKON_CHANGE_AF_AREA, listOf(x.toLong(), y.toLong()), 8_000)

    /**
     * Shutter release: 0x9207 InitiateCaptureRecInMedia(0xFFFFFFFF no pre-AF, 0 = card), falling back to
     * the single-parameter form on 0x2006 and to standard 0x100E InitiateCapture on 0x2005.
     */
    fun capture(): PtpResponse {
        var res = transport.command(PtpOp.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA, listOf(0xFFFFFFFFL, 0L), 10_000)
        if (res.code == PtpRc.PARAMETER_NOT_SUPPORTED) {
            res = transport.command(PtpOp.NIKON_INITIATE_CAPTURE_REC_IN_MEDIA, listOf(0xFFFFFFFFL), 10_000)
        }
        if (res.code == PtpRc.OPERATION_NOT_SUPPORTED) {
            res = transport.command(PtpOp.INITIATE_CAPTURE, listOf(0L, 0L), 10_000)
        }
        return res
    }

    fun startMovieRecording(): PtpResponse =
        transport.command(PtpOp.NIKON_START_MOVIE_REC_IN_CARD, emptyList(), 10_000)

    fun endMovieRecording(): PtpResponse =
        transport.command(PtpOp.NIKON_END_MOVIE_REC, emptyList(), 10_000)

    fun changeApplicationMode(enter: Boolean): PtpResponse =
        transport.command(PtpOp.NIKON_CHANGE_APPLICATION_MODE, listOf(if (enter) 1L else 0L), 5_000)

    // ---------------------------------------------------------------- helpers

    private fun dataInBytes(
        opcode: Int,
        params: List<Long>,
        maxBytes: Long,
        timeoutMs: Int = 0,
    ): Pair<PtpDataResult, ByteArray> {
        // Pre-size from the expected payload size: live-view frames (~0.5–1 MB) are fetched ~10 times per second
        // and would otherwise grow a 32-byte buffer through a dozen array copies on every frame.
        val hint = when {
            maxBytes >= 4L * 1024 * 1024 -> 512 * 1024
            maxBytes > 0 -> maxBytes.toInt().coerceIn(256, 1024 * 1024)
            else -> 256
        }
        val out = ByteArrayOutputStream(hint)
        val res = transport.dataIn(opcode, params, maxBytes, timeoutMs) { b, o, l -> out.write(b, o, l) }
        return res to out.toByteArray()
    }

    private fun bufferHint(length: Int): Int = length.coerceIn(256, 8 * 1024 * 1024)
}
