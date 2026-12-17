package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class CompressionPreviewBitmaps(
    val itemId: String,
    val before: Bitmap,
    val after: Bitmap,
    val afterLabel: String
) {
    fun recycleAll() {
        if (!before.isRecycled) before.recycle()
        if (!after.isRecycled) after.recycle()
    }
}

/**
 * Generates aligned Before/After preview bitmaps for both photos and videos so users can
 * drag a split-screen slider to inspect compression quality & resolution changes before exporting.
 */
object CompressionPreviewRenderer {

    private const val DEFAULT_MAX_PREVIEW_EDGE = 720

    suspend fun renderPreview(
        context: Context,
        itemId: String,
        uri: Uri,
        isVideo: Boolean,
        sourceWidth: Int,
        sourceHeight: Int,
        durationMs: Long,
        settings: MediaCompressionSettings,
        maxPreviewEdge: Int = DEFAULT_MAX_PREVIEW_EDGE
    ): CompressionPreviewBitmaps? = withContext(Dispatchers.Default) {
        val clean = settings.sanitized()
        val before = extractBeforeBitmap(
            context = context,
            uri = uri,
            isVideo = isVideo,
            durationMs = durationMs,
            maxPreviewEdge = maxPreviewEdge
        ) ?: return@withContext null

        try {
            coroutineContext.ensureActive()
            val origW = sourceWidth.takeIf { it > 0 } ?: before.width
            val origH = sourceHeight.takeIf { it > 0 } ?: before.height

            if (clean.mode == CompressionMode.LOSSLESS) {
                val copy = before.copy(Bitmap.Config.ARGB_8888, false)
                    ?: Bitmap.createScaledBitmap(before, before.width, before.height, false)
                return@withContext CompressionPreviewBitmaps(
                    itemId = itemId,
                    before = before,
                    after = copy,
                    afterLabel = "After · Lossless"
                )
            }

            val (targetW, targetH) = clean.resolveDimensions(origW, origH)
            val resScale = min(
                targetW.toFloat() / origW.coerceAtLeast(1).toFloat(),
                targetH.toFloat() / origH.coerceAtLeast(1).toFloat()
            ).coerceIn(0.05f, 1f)

            val simW = (before.width * resScale).roundToInt().coerceIn(2, before.width)
            val simH = (before.height * resScale).roundToInt().coerceIn(2, before.height)

            val downscaled = if (simW < before.width || simH < before.height) {
                FrameTransformer.scaleBitmapHighQuality(before, simW, simH)
            } else {
                before
            }

            val compressedBytes = ByteArrayOutputStream(32 * 1024)
            val format = when {
                isVideo -> Bitmap.CompressFormat.JPEG
                clean.photoFormat == PhotoLossyFormat.JPEG -> Bitmap.CompressFormat.JPEG
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Bitmap.CompressFormat.WEBP_LOSSY
                else -> @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
            }

            // Simulate visual compression impact using the selected quality setting
            val effectiveQuality = if (isVideo && clean.videoCodec == VideoCompressionCodec.H265) {
                (clean.qualityPercent + 6).coerceIn(20, 98)
            } else {
                clean.qualityPercent.coerceIn(15, 100)
            }

            val decodedAfter = try {
                downscaled.compress(format, effectiveQuality, compressedBytes)
                val raw = compressedBytes.toByteArray()
                BitmapFactory.decodeByteArray(raw, 0, raw.size)
            } finally {
                if (downscaled !== before && !downscaled.isRecycled) downscaled.recycle()
            }

            coroutineContext.ensureActive()
            val alignedAfter = if (decodedAfter != null) {
                try {
                    if (decodedAfter.width == before.width && decodedAfter.height == before.height) {
                        decodedAfter.copy(Bitmap.Config.ARGB_8888, false)
                            ?: Bitmap.createScaledBitmap(decodedAfter, before.width, before.height, true)
                    } else {
                        Bitmap.createScaledBitmap(decodedAfter, before.width, before.height, true)
                    }
                } finally {
                    if (!decodedAfter.isRecycled) decodedAfter.recycle()
                }
            } else {
                before.copy(Bitmap.Config.ARGB_8888, false)
                    ?: Bitmap.createScaledBitmap(before, before.width, before.height, true)
            }

            val label = if (isVideo) {
                "After · ${clean.resolution.label} · ${clean.qualityPercent}%"
            } else {
                "After · ${clean.resolution.label} · ${clean.photoFormat.label} ${clean.qualityPercent}%"
            }

            return@withContext CompressionPreviewBitmaps(
                itemId = itemId,
                before = before,
                after = alignedAfter,
                afterLabel = label
            )
        } catch (t: Throwable) {
            if (!before.isRecycled) before.recycle()
            throw t
        }
    }

    private fun extractBeforeBitmap(
        context: Context,
        uri: Uri,
        isVideo: Boolean,
        durationMs: Long,
        maxPreviewEdge: Int
    ): Bitmap? {
        val raw = if (isVideo) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                val targetUs = (durationMs * 200L).coerceIn(0L, (durationMs * 1000L).coerceAtLeast(0L))
                retriever.getFrameAtTime(targetUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            } catch (_: Throwable) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            runCatching {
                PhotoCompressionEngine.decodeOrientedBitmap(context, uri, targetShortEdgePx = maxPreviewEdge)
            }.getOrNull()
        } ?: return null

        val maxDim = max(raw.width, raw.height)
        if (maxDim <= maxPreviewEdge) return raw
        val scale = maxPreviewEdge.toDouble() / maxDim.toDouble()
        val dstW = (raw.width * scale).roundToInt().coerceAtLeast(2)
        val dstH = (raw.height * scale).roundToInt().coerceAtLeast(2)
        return try {
            FrameTransformer.scaleBitmapHighQuality(raw, dstW, dstH)
        } finally {
            if (!raw.isRecycled) raw.recycle()
        }
    }
}
