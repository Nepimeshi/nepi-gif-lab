package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.net.Uri
import android.provider.OpenableColumns
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Streaming, indexed animated & static WebP decoder implementing [VideoFrameSource].
 *
 * Parses RIFF/WEBP containers (`VP8X`, `ANIM`, `ANMF`, `ALPH`, `VP8 `, `VP8L`) so both
 * animated WebP sequences and static `.webp` images can be previewed, trimmed, cropped,
 * and converted into animated GIFs (or re-encoded WebP) offline.
 */
class AnimatedWebPFrameSource private constructor(
    override val metadata: VideoMetadata,
    private val backingFile: File,
    private val deleteFileOnClose: Boolean,
    private val canvasWidth: Int,
    private val canvasHeight: Int,
    private val bgColorArgb: Int,
    val frames: List<WebPFrameDescriptor>
) : VideoFrameSource {

    data class WebPFrameDescriptor(
        val index: Int,
        val startTimeUs: Long,
        val delayMs: Int,
        val x: Int,
        val y: Int,
        val width: Int,
        val height: Int,
        val disposeToBackground: Boolean,
        val doNotBlend: Boolean,
        val payloadOffset: Long,
        val payloadLength: Int
    )

    private var canvasBitmap: Bitmap? = null
    private var canvasDrawer: Canvas? = null
    private var lastRenderedIndex: Int = -1
    private var closed: Boolean = false

    private val blendPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val overwritePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }
    private val clearPaint = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC)
    }

    @Synchronized
    override fun getFrameAtTimeUs(timeUs: Long, maxEdgePx: Int?): Bitmap? {
        if (closed) return null
        return getFrameWithTimestampAtTimeUs(timeUs, maxEdgePx)?.bitmap
    }

    override fun resolveAuthoritativePtsUs(timeUs: Long): Long {
        if (frames.isEmpty()) return 0L
        return frames[findFrameIndexForTimeUs(timeUs)].startTimeUs
    }

    @Synchronized
    override fun getFrameWithTimestampAtTimeUs(timeUs: Long, maxEdgePx: Int?): DecodedVideoFrame? {
        if (closed) return null
        var ptsUs = 0L
        val targetBitmap = if (frames.isEmpty()) {
            decodeStaticBitmap()
        } else {
            val targetIdx = findFrameIndexForTimeUs(timeUs)
            ptsUs = frames[targetIdx].startTimeUs
            renderAnimatedFrameToCanvas(targetIdx)
        } ?: return null

        val maxDim = max(targetBitmap.width, targetBitmap.height)
        val finalBitmap = if (maxEdgePx != null && maxEdgePx > 0 && maxDim > maxEdgePx) {
            val scale = maxEdgePx.toDouble() / maxDim.toDouble()
            val dstW = (targetBitmap.width * scale).toInt().coerceAtLeast(2)
            val dstH = (targetBitmap.height * scale).toInt().coerceAtLeast(2)
            try {
                FrameTransformer.scaleBitmapHighQuality(targetBitmap, dstW, dstH)
            } finally {
                if (!targetBitmap.isRecycled) targetBitmap.recycle()
            }
        } else {
            targetBitmap
        }
        return DecodedVideoFrame(finalBitmap, ptsUs)
    }

    private fun decodeStaticBitmap(): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(backingFile.absolutePath, opts) ?: return null
        return if (decoded.config == Bitmap.Config.ARGB_8888) {
            decoded
        } else {
            val copy = decoded.copy(Bitmap.Config.ARGB_8888, false)
            decoded.recycle()
            copy
        }
    }

    private fun findFrameIndexForTimeUs(timeUs: Long): Int {
        if (frames.size <= 1) return 0
        val clampedUs = timeUs.coerceAtLeast(0L)
        var lo = 0
        var hi = frames.lastIndex
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (frames[mid].startTimeUs <= clampedUs) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

    private fun renderAnimatedFrameToCanvas(targetIndex: Int): Bitmap? {
        val canvasBmp = ensureCanvasBitmap()
        val canvas = canvasDrawer ?: Canvas(canvasBmp).also { canvasDrawer = it }

        if (lastRenderedIndex == targetIndex) {
            return canvasBmp.copy(Bitmap.Config.ARGB_8888, false)
        }

        val startIndex = if (lastRenderedIndex in 0 until targetIndex) {
            applyDisposal(canvas, frames[lastRenderedIndex])
            lastRenderedIndex + 1
        } else {
            canvasBmp.eraseColor(bgColorArgb)
            0
        }

        RandomAccessFile(backingFile, "r").use { raf ->
            for (idx in startIndex..targetIndex) {
                val frame = frames[idx]
                val frameBmp = decodeAnmfFrame(raf, frame)
                if (frameBmp != null) {
                    try {
                        val paint = if (frame.doNotBlend) overwritePaint else blendPaint
                        canvas.drawBitmap(frameBmp, frame.x.toFloat(), frame.y.toFloat(), paint)
                    } finally {
                        if (!frameBmp.isRecycled) frameBmp.recycle()
                    }
                }
                if (idx < targetIndex) {
                    applyDisposal(canvas, frame)
                }
            }
        }

        lastRenderedIndex = targetIndex
        return canvasBmp.copy(Bitmap.Config.ARGB_8888, false)
    }

    private fun ensureCanvasBitmap(): Bitmap {
        val existing = canvasBitmap
        if (existing != null && !existing.isRecycled) return existing
        val created = Bitmap.createBitmap(canvasWidth, canvasHeight, Bitmap.Config.ARGB_8888)
        created.eraseColor(bgColorArgb)
        canvasBitmap = created
        canvasDrawer = Canvas(created)
        lastRenderedIndex = -1
        return created
    }

    private fun applyDisposal(canvas: Canvas, frame: WebPFrameDescriptor) {
        if (!frame.disposeToBackground) return
        clearPaint.color = bgColorArgb
        canvas.drawRect(
            Rect(frame.x, frame.y, frame.x + frame.width, frame.y + frame.height),
            clearPaint
        )
    }

    private fun decodeAnmfFrame(raf: RandomAccessFile, frame: WebPFrameDescriptor): Bitmap? {
        if (frame.payloadLength <= 8) return null
        val payload = ByteArray(frame.payloadLength)
        raf.seek(frame.payloadOffset)
        raf.readFully(payload)

        // Check whether the ANMF sub-chunks contain an ALPH chunk (requires VP8X wrapper for BitmapFactory)
        var hasAlph = false
        var pos = 0
        val validSubChunks = ByteArrayOutputStream(payload.size)
        while (pos + 8 <= payload.size) {
            val tag = String(payload, pos, 4, Charsets.US_ASCII)
            val chunkSize = readInt32LE(payload, pos + 4)
            if (chunkSize < 0) break
            val paddedSize = chunkSize + (chunkSize and 1)
            val totalChunkBytes = 8 + paddedSize
            if (pos + totalChunkBytes > payload.size) {
                // Allow unpadded last chunk if truncated at exact chunkSize
                if (pos + 8 + chunkSize <= payload.size && (tag == "ALPH" || tag == "VP8 " || tag == "VP8L")) {
                    if (tag == "ALPH") hasAlph = true
                    validSubChunks.write(payload, pos, 8 + chunkSize)
                    if ((chunkSize and 1) != 0) validSubChunks.write(0)
                }
                break
            }
            if (tag == "ALPH" || tag == "VP8 " || tag == "VP8L") {
                if (tag == "ALPH") hasAlph = true
                validSubChunks.write(payload, pos, totalChunkBytes)
            }
            pos += totalChunkBytes
        }

        val subChunkBytes = validSubChunks.toByteArray()
        if (subChunkBytes.isEmpty()) return null

        val vp8xChunkSize = if (hasAlph) 18 else 0
        val riffSize = 4 + vp8xChunkSize + subChunkBytes.size
        val webpBytes = ByteArrayOutputStream(8 + riffSize)

        // RIFF header
        webpBytes.write("RIFF".toByteArray(Charsets.US_ASCII))
        writeInt32LE(webpBytes, riffSize)
        webpBytes.write("WEBP".toByteArray(Charsets.US_ASCII))

        // Synthesize VP8X when ALPH chunk is present so Android BitmapFactory decodes alpha
        if (hasAlph) {
            webpBytes.write("VP8X".toByteArray(Charsets.US_ASCII))
            writeInt32LE(webpBytes, 10)
            webpBytes.write(0x10) // Alpha flag
            webpBytes.write(0)
            webpBytes.write(0)
            webpBytes.write(0)
            writeUint24LE(webpBytes, (frame.width - 1).coerceAtLeast(0))
            writeUint24LE(webpBytes, (frame.height - 1).coerceAtLeast(0))
        }

        webpBytes.write(subChunkBytes)
        val encoded = webpBytes.toByteArray()
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(encoded, 0, encoded.size, opts) ?: return null
        return if (decoded.config == Bitmap.Config.ARGB_8888) {
            decoded
        } else {
            val copy = decoded.copy(Bitmap.Config.ARGB_8888, false)
            decoded.recycle()
            copy
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        canvasDrawer = null
        canvasBitmap?.let { if (!it.isRecycled) it.recycle() }
        canvasBitmap = null
        if (deleteFileOnClose) {
            runCatching { backingFile.delete() }
        }
    }

    companion object {
        private const val MIN_FRAME_DELAY_MS = 10

        fun isWebPHeader(bytes: ByteArray, length: Int = bytes.size): Boolean {
            if (length < 12) return false
            return bytes[0] == 'R'.code.toByte() &&
                bytes[1] == 'I'.code.toByte() &&
                bytes[2] == 'F'.code.toByte() &&
                bytes[3] == 'F'.code.toByte() &&
                bytes[8] == 'W'.code.toByte() &&
                bytes[9] == 'E'.code.toByte() &&
                bytes[10] == 'B'.code.toByte() &&
                bytes[11] == 'P'.code.toByte()
        }

        fun isWebPUri(context: Context, uri: Uri): Boolean {
            try {
                val mime = context.contentResolver.getType(uri)
                if (mime != null && mime.equals("image/webp", ignoreCase = true)) {
                    return true
                }
            } catch (_: Throwable) {
            }
            try {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val buffered = BufferedInputStream(stream, 16)
                    val header = ByteArray(12)
                    val read = buffered.read(header)
                    if (isWebPHeader(header, read)) return true
                }
            } catch (_: Throwable) {
            }
            val path = uri.lastPathSegment ?: uri.toString()
            return path.endsWith(".webp", ignoreCase = true)
        }

        fun open(context: Context, uri: Uri): AnimatedWebPFrameSource {
            val (displayName, queriedSize) = queryDisplayNameAndSize(context, uri)
            val tempFile = File.createTempFile("nepi_webp_src_", ".webp", context.cacheDir)
            try {
                val inputStream = context.contentResolver.openInputStream(uri)
                    ?: throw IllegalArgumentException("Unable to open WebP stream for the selected file.")
                inputStream.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                val sizeBytes = if (queriedSize > 0L) queriedSize else tempFile.length()
                return openFile(
                    file = tempFile,
                    uri = uri,
                    displayName = displayName,
                    fileSizeBytes = sizeBytes,
                    deleteOnClose = true
                )
            } catch (t: Throwable) {
                tempFile.delete()
                throw t
            }
        }

        fun openFile(
            file: File,
            uri: Uri = Uri.fromFile(file),
            displayName: String = file.name,
            fileSizeBytes: Long = file.length(),
            deleteOnClose: Boolean = false
        ): AnimatedWebPFrameSource {
            if (!file.exists() || file.length() < 12L) {
                throw IllegalArgumentException("Invalid or empty WebP file.")
            }

            val parsed = scanWebPIndex(file)
            val safePixelBudgetBytes = minOf(
                64L * 1024L * 1024L,
                (Runtime.getRuntime().maxMemory() / 4L).coerceAtLeast(16L * 1024L * 1024L)
            )
            if (parsed.frames.isNotEmpty()) {
                val canvasBytes = parsed.canvasWidth.toLong() * parsed.canvasHeight.toLong() * 4L
                if (parsed.canvasWidth !in 1..16383 ||
                    parsed.canvasHeight !in 1..16383 ||
                    canvasBytes <= 0L ||
                    canvasBytes > safePixelBudgetBytes
                ) {
                    throw IllegalArgumentException(
                        "Invalid or unsafe Animated WebP canvas dimensions (${parsed.canvasWidth}x${parsed.canvasHeight})."
                    )
                }
                val totalDurationMs = parsed.frames.sumOf { it.delayMs.toLong() }.coerceAtLeast(100L)
                val avgFps = ((parsed.frames.size * 1000.0) / totalDurationMs.toDouble())
                    .toFloat()
                    .coerceIn(1f, 120f)
                val delays = parsed.frames.map { it.delayMs }
                val timestampsUs = parsed.frames.map { it.startTimeUs }
                val isVariable = delays.distinct().size > 1

                val metadata = VideoMetadata(
                    uri = uri,
                    displayName = displayName,
                    rawWidth = parsed.canvasWidth,
                    rawHeight = parsed.canvasHeight,
                    metadataRotation = 0,
                    durationMs = totalDurationMs,
                    frameRate = avgFps,
                    fileSizeBytes = fileSizeBytes.coerceAtLeast(file.length()),
                    frameTimestampsUs = timestampsUs,
                    isVariableFrameRate = isVariable,
                    inputType = MediaInputType.WEBP,
                    frameDelaysMs = delays,
                    loopCount = parsed.loopCount,
                    hasTransparency = parsed.hasAlpha
                )

                return AnimatedWebPFrameSource(
                    metadata = metadata,
                    backingFile = file,
                    deleteFileOnClose = deleteOnClose,
                    canvasWidth = parsed.canvasWidth,
                    canvasHeight = parsed.canvasHeight,
                    bgColorArgb = parsed.bgColorArgb,
                    frames = parsed.frames
                )
            }

            // Static single-frame WebP fallback
            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            val width = boundsOpts.outWidth.takeIf { it > 0 } ?: parsed.canvasWidth
            val height = boundsOpts.outHeight.takeIf { it > 0 } ?: parsed.canvasHeight
            if (width <= 0 || height <= 0) {
                throw IllegalArgumentException("Invalid or unsupported WebP image.")
            }

            val metadata = VideoMetadata(
                uri = uri,
                displayName = displayName,
                rawWidth = width,
                rawHeight = height,
                metadataRotation = 0,
                durationMs = 1000L,
                frameRate = 1f,
                fileSizeBytes = fileSizeBytes.coerceAtLeast(file.length()),
                frameTimestampsUs = listOf(0L),
                isVariableFrameRate = false,
                inputType = MediaInputType.WEBP,
                frameDelaysMs = listOf(1000),
                loopCount = 0,
                hasTransparency = parsed.hasAlpha
            )

            return AnimatedWebPFrameSource(
                metadata = metadata,
                backingFile = file,
                deleteFileOnClose = deleteOnClose,
                canvasWidth = width,
                canvasHeight = height,
                bgColorArgb = Color.TRANSPARENT,
                frames = emptyList()
            )
        }

        private data class ParsedWebPIndex(
            val canvasWidth: Int,
            val canvasHeight: Int,
            val hasAlpha: Boolean,
            val bgColorArgb: Int,
            val loopCount: Int,
            val frames: List<WebPFrameDescriptor>
        )

        private fun scanWebPIndex(file: File): ParsedWebPIndex {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(12)
                raf.readFully(header)
                if (!isWebPHeader(header)) {
                    throw IllegalArgumentException("Selected file is not a valid RIFF/WEBP image.")
                }

                val fileLen = raf.length()
                var canvasW = 0
                var canvasH = 0
                var hasAlpha = false
                var bgColorArgb = Color.TRANSPARENT
                var loopCount = 0
                val frames = mutableListOf<WebPFrameDescriptor>()
                var cumulativeTimeUs = 0L

                val chunkHeader = ByteArray(8)
                while (raf.filePointer + 8L <= fileLen) {
                    val readCount = raf.read(chunkHeader)
                    if (readCount < 8) break
                    val tag = String(chunkHeader, 0, 4, Charsets.US_ASCII)
                    val chunkSize = readInt32LE(chunkHeader, 4).toLong()
                    if (chunkSize < 0L) break
                    val dataOffset = raf.filePointer
                    val nextChunkPos = (dataOffset + chunkSize + (chunkSize and 1L)).coerceAtMost(fileLen)

                    when (tag) {
                        "VP8X" -> {
                            if (chunkSize >= 10L && dataOffset + 10L <= fileLen) {
                                val vp8x = ByteArray(10)
                                raf.readFully(vp8x)
                                hasAlpha = (vp8x[0].toInt() and 0x10) != 0
                                canvasW = readUint24LE(vp8x, 4) + 1
                                canvasH = readUint24LE(vp8x, 7) + 1
                            }
                        }
                        "ANIM" -> {
                            if (chunkSize >= 6L && dataOffset + 6L <= fileLen) {
                                val anim = ByteArray(6)
                                raf.readFully(anim)
                                val b = anim[0].toInt() and 0xFF
                                val g = anim[1].toInt() and 0xFF
                                val r = anim[2].toInt() and 0xFF
                                val a = anim[3].toInt() and 0xFF
                                bgColorArgb = Color.argb(a, r, g, b)
                                loopCount = (anim[4].toInt() and 0xFF) or ((anim[5].toInt() and 0xFF) shl 8)
                            }
                        }
                        "ANMF" -> {
                            if (chunkSize > 16L && dataOffset + 16L <= fileLen) {
                                val anmfHeader = ByteArray(16)
                                raf.readFully(anmfHeader)
                                val x = readUint24LE(anmfHeader, 0) * 2
                                val y = readUint24LE(anmfHeader, 3) * 2
                                val w = readUint24LE(anmfHeader, 6) + 1
                                val h = readUint24LE(anmfHeader, 9) + 1
                                val rawDuration = readUint24LE(anmfHeader, 12)
                                val delayMs = rawDuration.coerceAtLeast(MIN_FRAME_DELAY_MS)
                                val flags = anmfHeader[15].toInt() and 0xFF
                                val disposeToBackground = (flags and 0x01) != 0
                                val doNotBlend = (flags and 0x02) != 0

                                val payloadOffset = dataOffset + 16L
                                val maxAvail = (fileLen - payloadOffset).coerceAtLeast(0L)
                                val payloadLength = (chunkSize - 16L).coerceAtMost(maxAvail).toInt()

                                frames.add(
                                    WebPFrameDescriptor(
                                        index = frames.size,
                                        startTimeUs = cumulativeTimeUs,
                                        delayMs = delayMs,
                                        x = x,
                                        y = y,
                                        width = w,
                                        height = h,
                                        disposeToBackground = disposeToBackground,
                                        doNotBlend = doNotBlend,
                                        payloadOffset = payloadOffset,
                                        payloadLength = payloadLength
                                    )
                                )
                                cumulativeTimeUs += delayMs.toLong() * 1000L
                                if (x + w > canvasW) canvasW = x + w
                                if (y + h > canvasH) canvasH = y + h
                            }
                        }
                        "ALPH" -> {
                            hasAlpha = true
                        }
                    }

                    raf.seek(nextChunkPos)
                }

                return ParsedWebPIndex(
                    canvasWidth = canvasW,
                    canvasHeight = canvasH,
                    hasAlpha = hasAlpha,
                    bgColorArgb = bgColorArgb,
                    loopCount = loopCount,
                    frames = frames
                )
            }
        }

        private fun readInt32LE(bytes: ByteArray, offset: Int): Int {
            return (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
                ((bytes[offset + 3].toInt() and 0xFF) shl 24)
        }

        private fun readUint24LE(bytes: ByteArray, offset: Int): Int {
            return (bytes[offset].toInt() and 0xFF) or
                ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
                ((bytes[offset + 2].toInt() and 0xFF) shl 16)
        }

        private fun writeInt32LE(out: ByteArrayOutputStream, value: Int) {
            out.write(value and 0xFF)
            out.write((value ushr 8) and 0xFF)
            out.write((value ushr 16) and 0xFF)
            out.write((value ushr 24) and 0xFF)
        }

        private fun writeUint24LE(out: ByteArrayOutputStream, value: Int) {
            out.write(value and 0xFF)
            out.write((value ushr 8) and 0xFF)
            out.write((value ushr 16) and 0xFF)
        }

        private fun queryDisplayNameAndSize(context: Context, uri: Uri): Pair<String, Long> {
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "animation.webp"
            var size = 0L
            try {
                context.contentResolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) {
                            cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                        }
                        if (sizeIdx >= 0) {
                            size = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
            return name to size
        }
    }
}
