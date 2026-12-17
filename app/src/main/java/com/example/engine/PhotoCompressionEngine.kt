package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.min

data class CompressedMediaResult(
    val outputFile: File,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val originalSizeBytes: Long,
    val compressedSizeBytes: Long,
    val skippedAlreadyOptimal: Boolean = false,
    val actualFormatLabel: String? = null,
    val usedLossyFallback: Boolean = false
)

/**
 * Offline photo compressor supporting both true lossless (WebP Lossless / PNG) and
 * lossy compression (WebP / JPEG) with optional automatic target-file-size tuning
 * that never scales below 240p short edge.
 */
object PhotoCompressionEngine {

    suspend fun compressPhoto(
        context: Context,
        uri: Uri,
        settings: MediaCompressionSettings,
        outputFile: File
    ): CompressedMediaResult = withContext(Dispatchers.Default) {
        val clean = settings.sanitized()
        val originalBytes = queryUriSizeBytes(context, uri)
        val decodeTargetShortEdge = if (clean.mode == CompressionMode.LOSSY) {
            clean.resolution.shortEdgePx
        } else {
            null
        }
        val sourceBitmap = decodeOrientedBitmap(context, uri, decodeTargetShortEdge)
            ?: throw IOException("Unable to decode the selected image.")

        try {
            coroutineContext.ensureActive()
            outputFile.parentFile?.mkdirs()

            if (clean.mode == CompressionMode.LOSSLESS) {
                val (format, mime) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Bitmap.CompressFormat.WEBP_LOSSLESS to "image/webp"
                } else {
                    Bitmap.CompressFormat.PNG to "image/png"
                }
                writeBitmap(sourceBitmap, format, 100, outputFile)
                var finalMime = mime
                var usedLossyFallback = false

                // If true lossless inflates an already-compressed photo (e.g. camera JPEG),
                // fall back to visually-lossless WebP; if still not smaller, skip cleanly.
                if (originalBytes > 0L && outputFile.length() >= originalBytes) {
                    val vLosslessFormat = resolveLossyCompressFormat(PhotoLossyFormat.WEBP)
                    writeBitmap(sourceBitmap, vLosslessFormat, 90, outputFile)
                    if (outputFile.length() >= originalBytes) {
                        writeBitmap(sourceBitmap, vLosslessFormat, 82, outputFile)
                    }
                    finalMime = PhotoLossyFormat.WEBP.mimeType
                    usedLossyFallback = true
                }

                val formatLabel = when {
                    usedLossyFallback -> "WebP (Visually Lossless)"
                    finalMime == "image/png" -> "PNG Lossless"
                    else -> "WebP Lossless"
                }

                if (originalBytes > 0L && outputFile.length() >= originalBytes) {
                    runCatching { outputFile.delete() }
                    return@withContext CompressedMediaResult(
                        outputFile = outputFile,
                        mimeType = finalMime,
                        width = sourceBitmap.width,
                        height = sourceBitmap.height,
                        originalSizeBytes = originalBytes,
                        compressedSizeBytes = originalBytes,
                        skippedAlreadyOptimal = true,
                        actualFormatLabel = formatLabel,
                        usedLossyFallback = usedLossyFallback
                    )
                }

                return@withContext CompressedMediaResult(
                    outputFile = outputFile,
                    mimeType = finalMime,
                    width = sourceBitmap.width,
                    height = sourceBitmap.height,
                    originalSizeBytes = originalBytes,
                    compressedSizeBytes = outputFile.length(),
                    actualFormatLabel = formatLabel,
                    usedLossyFallback = usedLossyFallback
                )
            }

            val compressFormat = resolveLossyCompressFormat(clean.photoFormat)
            val targetBytes = clean.targetSizeBytes

            if (targetBytes == null) {
                val (outW, outH) = clean.resolveDimensions(sourceBitmap.width, sourceBitmap.height)
                val scaled = scaleIfNeeded(sourceBitmap, outW, outH)
                try {
                    writeBitmap(scaled, compressFormat, clean.qualityPercent, outputFile)
                    val outSize = outputFile.length()
                    if (originalBytes > 0L && outSize >= originalBytes) {
                        runCatching { outputFile.delete() }
                        return@withContext CompressedMediaResult(
                            outputFile = outputFile,
                            mimeType = clean.photoFormat.mimeType,
                            width = scaled.width,
                            height = scaled.height,
                            originalSizeBytes = originalBytes,
                            compressedSizeBytes = originalBytes,
                            skippedAlreadyOptimal = true
                        )
                    }
                    return@withContext CompressedMediaResult(
                        outputFile = outputFile,
                        mimeType = clean.photoFormat.mimeType,
                        width = scaled.width,
                        height = scaled.height,
                        originalSizeBytes = originalBytes,
                        compressedSizeBytes = outSize
                    )
                } finally {
                    if (scaled !== sourceBitmap && !scaled.isRecycled) scaled.recycle()
                }
            }

            // Target-size mode: keep resolution as high as possible, searching quality then stepping down >= 240p
            val srcShort = min(sourceBitmap.width, sourceBitmap.height)
            val resCandidates = if (clean.keepResolutionForTargetSize) {
                listOf(clean.resolution)
            } else {
                CompressionResolution.entries
                    .filter { it.shortEdgePx == null || (it.shortEdgePx >= MediaCompressionSettings.MIN_SHORT_EDGE_PX && it.shortEdgePx < srcShort) }
                    .filter {
                        val requestedIdx = CompressionResolution.entries.indexOf(clean.resolution)
                        CompressionResolution.entries.indexOf(it) >= requestedIdx
                    }
                    .ifEmpty { listOf(CompressionResolution.P240) }
            }

            var finalWidth = sourceBitmap.width
            var finalHeight = sourceBitmap.height

            for (res in resCandidates) {
                coroutineContext.ensureActive()
                val resSettings = clean.copy(resolution = res)
                val (outW, outH) = resSettings.resolveDimensions(sourceBitmap.width, sourceBitmap.height)
                val scaled = scaleIfNeeded(sourceBitmap, outW, outH)
                try {
                    finalWidth = scaled.width
                    finalHeight = scaled.height

                    // Encode in memory during binary search to eliminate repeated disk I/O
                    val encodedScratch = ByteArrayOutputStream(64 * 1024)

                    // Try max quality first
                    encodeBitmapToStream(scaled, compressFormat, 92, encodedScratch)
                    if (encodedScratch.size().toLong() <= targetBytes) {
                        writeBytesToFile(encodedScratch.toByteArray(), outputFile)
                        break
                    }

                    // Check minimum quality before binary searching
                    encodeBitmapToStream(scaled, compressFormat, 25, encodedScratch)
                    if (encodedScratch.size().toLong() > targetBytes && res != resCandidates.last()) {
                        // Even at q=25 this resolution exceeds target; step down resolution
                        continue
                    }

                    // Binary search quality in 25..92 for largest quality <= targetBytes
                    var lo = 25
                    var hi = 92
                    var bestBytes: ByteArray = encodedScratch.toByteArray()
                    while (lo <= hi) {
                        coroutineContext.ensureActive()
                        val mid = (lo + hi) ushr 1
                        encodeBitmapToStream(scaled, compressFormat, mid, encodedScratch)
                        if (encodedScratch.size().toLong() <= targetBytes) {
                            bestBytes = encodedScratch.toByteArray()
                            lo = mid + 1
                        } else {
                            hi = mid - 1
                        }
                    }
                    writeBytesToFile(bestBytes, outputFile)
                    break
                } finally {
                    if (scaled !== sourceBitmap && !scaled.isRecycled) scaled.recycle()
                }
            }

            val outLen = outputFile.length()
            if (originalBytes > 0L && outLen >= originalBytes) {
                runCatching { outputFile.delete() }
                return@withContext CompressedMediaResult(
                    outputFile = outputFile,
                    mimeType = clean.photoFormat.mimeType,
                    width = finalWidth,
                    height = finalHeight,
                    originalSizeBytes = originalBytes,
                    compressedSizeBytes = originalBytes,
                    skippedAlreadyOptimal = true
                )
            }

            CompressedMediaResult(
                outputFile = outputFile,
                mimeType = clean.photoFormat.mimeType,
                width = finalWidth,
                height = finalHeight,
                originalSizeBytes = originalBytes,
                compressedSizeBytes = outLen
            )
        } finally {
            if (!sourceBitmap.isRecycled) sourceBitmap.recycle()
        }
    }

    private fun resolveLossyCompressFormat(photoFormat: PhotoLossyFormat): Bitmap.CompressFormat {
        return when (photoFormat) {
            PhotoLossyFormat.JPEG -> Bitmap.CompressFormat.JPEG
            PhotoLossyFormat.WEBP -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
        }
    }

    private fun scaleIfNeeded(source: Bitmap, outW: Int, outH: Int): Bitmap {
        if (source.width == outW && source.height == outH) return source
        return FrameTransformer.scaleBitmapHighQuality(source, outW, outH)
    }

    private fun encodeBitmapForFormat(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat,
        quality: Int,
        out: OutputStream
    ) {
        val targetBitmap = if (format == Bitmap.CompressFormat.JPEG &&
            (bitmap.hasAlpha() || bitmap.config == Bitmap.Config.ARGB_8888)
        ) {
            compositeOntoWhiteIfAlpha(bitmap)
        } else {
            bitmap
        }
        try {
            if (!targetBitmap.compress(format, quality.coerceIn(0, 100), out)) {
                throw IOException("Failed to encode compressed image.")
            }
        } finally {
            if (targetBitmap !== bitmap && !targetBitmap.isRecycled) {
                targetBitmap.recycle()
            }
        }
    }

    private fun compositeOntoWhiteIfAlpha(bitmap: Bitmap): Bitmap {
        val w = bitmap.width.coerceAtLeast(1)
        val h = bitmap.height.coerceAtLeast(1)
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var changed = false
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = (p ushr 24) and 0xFF
            if (a < 255) {
                changed = true
                val invA = 255 - a
                val r = (((p ushr 16) and 0xFF) * a + 255 * invA + 127) / 255
                val g = (((p ushr 8) and 0xFF) * a + 255 * invA + 127) / 255
                val b = ((p and 0xFF) * a + 255 * invA + 127) / 255
                pixels[i] = Color.rgb(r, g, b)
            }
        }
        if (!changed) return bitmap
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setHasAlpha(false)
        out.setPixels(pixels, 0, w, 0, 0, w, h)
        return out
    }

    private fun encodeBitmapToStream(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat,
        quality: Int,
        out: ByteArrayOutputStream
    ) {
        out.reset()
        encodeBitmapForFormat(bitmap, format, quality, out)
    }

    private fun writeBytesToFile(bytes: ByteArray, outputFile: File) {
        FileOutputStream(outputFile).use { fos ->
            fos.write(bytes)
            fos.flush()
        }
    }

    private fun writeBitmap(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat,
        quality: Int,
        outputFile: File
    ) {
        FileOutputStream(outputFile).use { fos ->
            encodeBitmapForFormat(bitmap, format, quality, fos)
            fos.flush()
        }
    }

    fun decodeOrientedBitmap(
        context: Context,
        uri: Uri,
        targetShortEdgePx: Int? = null
    ): Bitmap? {
        var sampleSize = 1
        if (targetShortEdgePx != null && targetShortEdgePx > 0) {
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            val rawShort = min(boundsOpts.outWidth, boundsOpts.outHeight)
            val minNeededShort = targetShortEdgePx * 2
            while (rawShort > 0 && (rawShort / (sampleSize * 2)) >= minNeededShort) {
                sampleSize *= 2
            }
        }

        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inSampleSize = sampleSize
        }
        val decoded = context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        } ?: return null

        val orientation = runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                ExifInterface(stream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        }.getOrNull() ?: ExifInterface.ORIENTATION_NORMAL

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return decoded
        }

        return try {
            val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            if (transformed !== decoded) decoded.recycle()
            transformed
        } catch (t: Throwable) {
            if (!decoded.isRecycled) decoded.recycle()
            throw t
        }
    }

    fun queryUriSizeBytes(context: Context, uri: Uri): Long {
        if (uri.scheme == "file") {
            uri.path?.let { return File(it).length() }
        }
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && cursor.moveToFirst()) {
                    val sz = cursor.getLong(idx)
                    if (sz > 0L) return sz
                }
            }
        }
        val afdLen = runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        }.getOrDefault(-1L)
        if (afdLen > 0L) return afdLen

        // Fallback when provider reports UNKNOWN_LENGTH (-1): count actual stream bytes
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val r = stream.read(buf)
                    if (r <= 0) break
                    total += r
                }
                total
            } ?: 0L
        }.getOrDefault(0L).coerceAtLeast(0L)
    }
}
