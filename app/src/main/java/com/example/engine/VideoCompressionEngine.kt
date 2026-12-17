package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Offline video compressor supporting:
 * - **Lossless**: bit-exact container remux via [MediaExtractor] + [MediaMuxer] without re-encoding.
 * - **Lossy**: H.264 re-encode via [MediaCodec] with configurable resolution (never below 240p),
 *   frame rate (never below 14 FPS), quality / target file size, and audio track passthrough.
 */
object VideoCompressionEngine {

    private const val AVC_MIME = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val HEVC_MIME = MediaFormat.MIMETYPE_VIDEO_HEVC
    private const val TIMEOUT_US = 10_000L

    fun isHevcEncoderAvailable(): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(HEVC_MIME, ignoreCase = true) }
        }
    }.getOrDefault(false)

    suspend fun compressVideo(
        context: Context,
        uri: Uri,
        settings: MediaCompressionSettings,
        outputFile: File,
        onProgress: (Float) -> Unit = {}
    ): CompressedMediaResult = withContext(Dispatchers.Default) {
        val clean = settings.sanitized()
        val originalSize = PhotoCompressionEngine.queryUriSizeBytes(context, uri)
        outputFile.parentFile?.mkdirs()

        if (clean.mode == CompressionMode.LOSSLESS) {
            // Visually lossless high-efficiency re-encode (original resolution & FPS, H.265/H.264)
            val visuallyLossless = clean.copy(
                mode = CompressionMode.LOSSY,
                resolution = CompressionResolution.ORIGINAL,
                useOriginalFps = true,
                qualityPercent = 90,
                videoCodec = VideoCompressionCodec.H265,
                targetSizeBytes = null
            )
            val transcoded = try {
                transcodeLossy(
                    context = context,
                    uri = uri,
                    settings = visuallyLossless,
                    outputFile = outputFile,
                    originalSize = originalSize,
                    maxSourceBitrateFraction = 0.82,
                    isVisuallyLosslessMode = true,
                    onProgress = onProgress
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }

            if (transcoded != null &&
                !transcoded.skippedAlreadyOptimal &&
                transcoded.compressedSizeBytes > 0L &&
                (originalSize <= 0L || transcoded.compressedSizeBytes < originalSize)
            ) {
                return@withContext transcoded
            }
            coroutineContext.ensureActive()
            return@withContext remuxLossless(context, uri, outputFile, originalSize, onProgress)
        }

        return@withContext transcodeLossy(context, uri, clean, outputFile, originalSize, onProgress = onProgress)
    }

    private suspend fun remuxLossless(
        context: Context,
        uri: Uri,
        outputFile: File,
        originalSize: Long,
        onProgress: (Float) -> Unit
    ): CompressedMediaResult {
        val extractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var width = 0
        var height = 0
        var durationUs = 0L
        var rotation = 0
        var failed = false

        try {
            extractor.setDataSource(context, uri, null)

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
                durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull() ?: 0L) * 1000L
            } finally {
                runCatching { retriever.release() }
            }

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            if (rotation in setOf(0, 90, 180, 270)) {
                muxer.setOrientationHint(rotation)
            }

            val trackMap = mutableMapOf<Int, Int>()
            var maxInputBuffer = 256 * 1024
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") || mime.startsWith("audio/")) {
                    if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                        maxInputBuffer = maxOf(maxInputBuffer, format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                    }
                    if (mime.startsWith("video/") && width == 0) {
                        if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                            width = format.getInteger(MediaFormat.KEY_WIDTH)
                        }
                        if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                            height = format.getInteger(MediaFormat.KEY_HEIGHT)
                        }
                    }
                    val muxerIdx = runCatching { muxer.addTrack(format) }.getOrNull() ?: continue
                    trackMap[i] = muxerIdx
                    extractor.selectTrack(i)
                }
            }

            if (trackMap.isEmpty()) {
                throw IOException("No supported video or audio tracks found in file.")
            }

            muxer.start()
            val buffer = ByteBuffer.allocateDirect(maxInputBuffer.coerceIn(256 * 1024, 2 * 1024 * 1024))
            val info = MediaCodec.BufferInfo()

            while (true) {
                coroutineContext.ensureActive()
                buffer.clear()
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break

                val trackIdx = extractor.sampleTrackIndex
                val muxerIdx = trackMap[trackIdx]
                if (muxerIdx != null) {
                    info.offset = 0
                    info.size = sampleSize
                    info.presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                    @Suppress("DEPRECATION")
                    val rawFlags = extractor.sampleFlags
                    info.flags = if ((rawFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                        MediaCodec.BUFFER_FLAG_KEY_FRAME
                    } else {
                        0
                    }
                    muxer.writeSampleData(muxerIdx, buffer, info)

                    if (durationUs > 0L) {
                        onProgress((info.presentationTimeUs.toFloat() / durationUs.toFloat()).coerceIn(0f, 0.99f))
                    }
                }
                extractor.advance()
            }

            muxer.stop()
            if (!outputFile.exists() || outputFile.length() == 0L) {
                throw IOException("Lossless remux produced an empty output file.")
            }
            onProgress(1f)

            val orientedW = if (rotation == 90 || rotation == 270) height else width
            val orientedH = if (rotation == 90 || rotation == 270) width else height
            val outLen = outputFile.length()

            if (originalSize > 0L && outLen >= originalSize) {
                runCatching { outputFile.delete() }
                return CompressedMediaResult(
                    outputFile = outputFile,
                    mimeType = "video/mp4",
                    width = orientedW,
                    height = orientedH,
                    originalSizeBytes = originalSize,
                    compressedSizeBytes = originalSize,
                    skippedAlreadyOptimal = true,
                    actualFormatLabel = "Lossless MP4 (Remux)"
                )
            }

            return CompressedMediaResult(
                outputFile = outputFile,
                mimeType = "video/mp4",
                width = orientedW,
                height = orientedH,
                originalSizeBytes = originalSize,
                compressedSizeBytes = outLen,
                actualFormatLabel = "Lossless MP4 (Remux)"
            )
        } catch (t: Throwable) {
            failed = true
            throw t
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            if (failed) {
                runCatching { outputFile.delete() }
            }
        }
    }

    private suspend fun transcodeLossy(
        context: Context,
        uri: Uri,
        settings: MediaCompressionSettings,
        outputFile: File,
        originalSize: Long,
        maxSourceBitrateFraction: Double? = null,
        isVisuallyLosslessMode: Boolean = false,
        onProgress: (Float) -> Unit
    ): CompressedMediaResult {
        val frameSource = AndroidVideoFrameSource.open(context, uri)
        val audioExtractor = MediaExtractor()
        var codec: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var aiInterpolator: Rife49OnnxInterpolator? = null
        var cachedGapFrames: List<Bitmap> = emptyList()
        var failed = false

        try {
            val meta = frameSource.metadata
            val (outW, outH) = settings.resolveDimensions(meta.orientedWidth, meta.orientedHeight)
            val baseTargetFps = settings.resolveVideoFps(meta.frameRate)
            val aiEnabled = settings.aiSmoothMotionEnabled && settings.smoothMotionMode != SmoothMotionMode.OFF
            val aiIntermediatePerGap = if (!aiEnabled) {
                0
            } else {
                when (settings.smoothMotionMode) {
                    SmoothMotionMode.OFF -> 0
                    SmoothMotionMode.X2 -> 1
                    SmoothMotionMode.X3 -> 2
                    SmoothMotionMode.X4 -> 3
                    SmoothMotionMode.CUSTOM -> {
                        val ratio = kotlin.math.round(settings.smoothMotionCustomFps / baseTargetFps.coerceAtLeast(1f))
                            .toInt()
                            .coerceIn(1, 4)
                        (ratio - 1).coerceAtLeast(0)
                    }
                }
            }
            val targetFps = if (aiIntermediatePerGap > 0) {
                (baseTargetFps * (aiIntermediatePerGap + 1)).coerceAtMost(120f)
            } else {
                baseTargetFps
            }
            if (aiIntermediatePerGap > 0) {
                val modelManager = InterpolationModelManager(context)
                if (!modelManager.isModelReady()) {
                    val dl = modelManager.ensureModelDownloaded()
                    if (dl.isFailure) {
                        throw IllegalStateException(
                            "RIFE 4.9 model unavailable for AI Smooth Motion.",
                            dl.exceptionOrNull()
                        )
                    }
                }
                aiInterpolator = Rife49OnnxInterpolator(modelManager.modelFile)
            }
            val durationMs = meta.durationMs.coerceAtLeast(250L)

            // Inspect optional audio track for passthrough & bitrate budgeting
            audioExtractor.setDataSource(context, uri, null)
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            var audioBitrateBps = 0
            for (i in 0 until audioExtractor.trackCount) {
                val fmt = audioExtractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    audioBitrateBps = if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                        fmt.getInteger(MediaFormat.KEY_BIT_RATE).coerceIn(32_000, 192_000)
                    } else {
                        96_000
                    }
                    break
                }
            }

            val effectiveCodec = if (settings.videoCodec == VideoCompressionCodec.H265 && isHevcEncoderAvailable()) {
                VideoCompressionCodec.H265
            } else {
                VideoCompressionCodec.H264
            }

            val rawVideoBitrateBps = computeTargetVideoBitrate(
                outW = outW,
                outH = outH,
                targetFps = targetFps,
                durationMs = durationMs,
                settings = settings,
                effectiveCodec = effectiveCodec,
                audioBitrateBps = audioBitrateBps
            )
            val videoBitrateBps = if (maxSourceBitrateFraction != null && originalSize > 0L) {
                val durationSec = (durationMs / 1000.0).coerceAtLeast(0.5)
                val sourceTotalBps = (originalSize * 8.0) / durationSec
                val sourceVideoCap = ((sourceTotalBps - audioBitrateBps) * maxSourceBitrateFraction)
                    .roundToInt()
                    .coerceAtLeast(100_000)
                min(rawVideoBitrateBps, sourceVideoCap)
            } else {
                rawVideoBitrateBps
            }

            fun buildEncoderFormat(mime: String, profile: Int?): MediaFormat =
                MediaFormat.createVideoFormat(mime, outW, outH).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                    setInteger(MediaFormat.KEY_BIT_RATE, videoBitrateBps)
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    setInteger(MediaFormat.KEY_FRAME_RATE, targetFps.roundToInt().coerceAtLeast(14))
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                    setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
                    setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
                    setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                    if (profile != null) {
                        setInteger(MediaFormat.KEY_PROFILE, profile)
                    }
                }

            val candidates = if (effectiveCodec == VideoCompressionCodec.H265) {
                listOf(
                    HEVC_MIME to buildEncoderFormat(HEVC_MIME, MediaCodecInfo.CodecProfileLevel.HEVCProfileMain),
                    HEVC_MIME to buildEncoderFormat(HEVC_MIME, null),
                    AVC_MIME to buildEncoderFormat(AVC_MIME, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh),
                    AVC_MIME to buildEncoderFormat(AVC_MIME, null)
                )
            } else {
                listOf(
                    AVC_MIME to buildEncoderFormat(AVC_MIME, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh),
                    AVC_MIME to buildEncoderFormat(AVC_MIME, null)
                )
            }

            val (configuredCodec, configuredMime) = configureVideoEncoder(candidates)
            codec = configuredCodec
            codec.start()

            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            var videoMuxerTrack = -1
            var audioMuxerTrack = -1
            if (audioFormat != null) {
                audioMuxerTrack = runCatching { muxer.addTrack(audioFormat) }.getOrDefault(-1)
            }
            var muxerStarted = false

            val frameIntervalUs = (1_000_000.0 / targetFps.toDouble()).roundToLong().coerceAtLeast(1000L)
            val totalDurationUs = durationMs * 1000L
            val totalFrames = ((totalDurationUs.toDouble() / frameIntervalUs.toDouble()).toInt()).coerceAtLeast(1)
            val decodeMaxEdge = maxOf(outW, outH)

            // Reusable per-session buffers to eliminate per-frame heap allocations & GC churn
            val reusableArgb = IntArray(outW * outH)
            val reusableYRow = ByteArray(outW)
            val reusableNv12 = ByteArray(outW * outH * 3 / 2)

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var frameIndex = 0
            var idlePollsAfterEos = 0
            val srcIntervalUs = (1_000_000.0 / baseTargetFps.toDouble()).roundToLong().coerceAtLeast(1000L)
            var cachedGapIdx = -1

            fun decodeScaledSourceFrame(ptsUs: Long): Bitmap {
                val rawBmp = frameSource.getFrameAtTimeUs(ptsUs, decodeMaxEdge)
                return if (rawBmp != null) {
                    try {
                        if (rawBmp.width == outW && rawBmp.height == outH) {
                            rawBmp
                        } else {
                            FrameTransformer.scaleBitmapHighQuality(rawBmp, outW, outH)
                        }
                    } finally {
                        if (rawBmp.width != outW || rawBmp.height != outH) {
                            if (!rawBmp.isRecycled) rawBmp.recycle()
                        }
                    }
                } else {
                    Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                }
            }

            while (!outputDone) {
                    coroutineContext.ensureActive()

                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            if (frameIndex >= totalFrames) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    (frameIndex.toLong() * frameIntervalUs),
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                val ptsUs = frameIndex.toLong() * frameIntervalUs
                                val scaledBmp = if (aiInterpolator != null && aiIntermediatePerGap > 0) {
                                    val subCount = aiIntermediatePerGap + 1
                                    val gapIdx = frameIndex / subCount
                                    val subIdx = frameIndex % subCount
                                    if (gapIdx != cachedGapIdx) {
                                        cachedGapFrames.forEach { if (!it.isRecycled) it.recycle() }
                                        val s0 = decodeScaledSourceFrame(gapIdx.toLong() * srcIntervalUs)
                                        val s1 = decodeScaledSourceFrame(((gapIdx + 1).toLong() * srcIntervalUs).coerceAtMost(totalDurationUs))
                                        val mids = InterpolationScheduler.interpolateBetween(
                                            interpolator = aiInterpolator,
                                            frame0 = s0,
                                            frame1 = s1,
                                            intermediateCount = aiIntermediatePerGap
                                        )
                                        s1.recycle()
                                        cachedGapFrames = listOf(s0) + mids
                                        cachedGapIdx = gapIdx
                                    }
                                    cachedGapFrames[subIdx]
                                } else {
                                    decodeScaledSourceFrame(ptsUs)
                                }

                                try {
                                    val bytesWritten = fillCodecInputFromBitmap(
                                        codec = codec,
                                        inputIndex = inIdx,
                                        bitmap = scaledBmp,
                                        width = outW,
                                        height = outH,
                                        argbScratch = reusableArgb,
                                        yRowScratch = reusableYRow,
                                        nv12Scratch = reusableNv12
                                    )
                                    codec.queueInputBuffer(inIdx, 0, bytesWritten, ptsUs, 0)
                                } finally {
                                    if (aiInterpolator == null || aiIntermediatePerGap == 0) {
                                        if (!scaledBmp.isRecycled) scaledBmp.recycle()
                                    }
                                }

                                frameIndex++
                                onProgress((frameIndex.toFloat() / totalFrames.toFloat() * 0.90f).coerceIn(0f, 0.90f))
                            }
                        }
                    }

                    // Drain all available encoder output buffers per iteration to prevent pipeline stalls
                    var pollTimeoutUs = if (inputDone) TIMEOUT_US else 0L
                    var madeOutputProgress = false
                    while (!outputDone) {
                        val outIdx = codec.dequeueOutputBuffer(bufferInfo, pollTimeoutUs)
                        pollTimeoutUs = 0L
                        when {
                            outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                madeOutputProgress = true
                                if (!muxerStarted) {
                                    videoMuxerTrack = muxer.addTrack(codec.outputFormat)
                                    muxer.start()
                                    muxerStarted = true
                                }
                            }
                            outIdx >= 0 -> {
                                madeOutputProgress = true
                                val encodedData = codec.getOutputBuffer(outIdx)
                                if (encodedData != null && bufferInfo.size > 0 &&
                                    (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                                    muxerStarted && videoMuxerTrack >= 0
                                ) {
                                    encodedData.position(bufferInfo.offset)
                                    encodedData.limit(bufferInfo.offset + bufferInfo.size)
                                    muxer.writeSampleData(videoMuxerTrack, encodedData, bufferInfo)
                                }
                                codec.releaseOutputBuffer(outIdx, false)
                                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                    outputDone = true
                                }
                            }
                            else -> break
                        }
                    }

                    if (inputDone && !outputDone) {
                        if (madeOutputProgress) {
                            idlePollsAfterEos = 0
                        } else {
                            idlePollsAfterEos++
                            if (idlePollsAfterEos > 500) {
                                throw IOException("Video encoder stalled before finishing output stream.")
                            }
                        }
                    }
                }

                // Copy audio track samples if present and muxer started
                if (muxerStarted && audioTrackIndex >= 0 && audioMuxerTrack >= 0) {
                    audioExtractor.selectTrack(audioTrackIndex)
                    val audioBuf = ByteBuffer.allocateDirect(512 * 1024)
                    val audioInfo = MediaCodec.BufferInfo()
                    while (true) {
                        coroutineContext.ensureActive()
                        audioBuf.clear()
                        val sampleSize = audioExtractor.readSampleData(audioBuf, 0)
                        if (sampleSize < 0) break
                        val sampleTime = audioExtractor.sampleTime
                        if (sampleTime > totalDurationUs) break
                        audioInfo.offset = 0
                        audioInfo.size = sampleSize
                        audioInfo.presentationTimeUs = sampleTime.coerceAtLeast(0L)
                        @Suppress("DEPRECATION")
                        val rawAudioFlags = audioExtractor.sampleFlags
                        audioInfo.flags = if ((rawAudioFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                            MediaCodec.BUFFER_FLAG_KEY_FRAME
                        } else {
                            0
                        }
                        muxer.writeSampleData(audioMuxerTrack, audioBuf, audioInfo)
                        audioExtractor.advance()
                    }
                }

                if (!muxerStarted) {
                    throw IOException("Video encoder failed to emit output format.")
                }
                muxer.stop()
                if (!outputFile.exists() || outputFile.length() == 0L) {
                    throw IOException("Video encoding produced an empty output file.")
                }
                onProgress(1f)

            val outLen = outputFile.length()
            val shortCodec = if (configuredMime.equals(HEVC_MIME, ignoreCase = true)) {
                "H.265 (HEVC)"
            } else {
                "H.264 (AVC)"
            }
            val formatLabel = if (isVisuallyLosslessMode) {
                if (configuredMime.equals(HEVC_MIME, ignoreCase = true)) {
                    "H.265 Visually Lossless · MP4"
                } else {
                    "H.264 Visually Lossless · MP4"
                }
            } else {
                "$shortCodec · MP4"
            }

            if (originalSize > 0L && outLen >= originalSize) {
                runCatching { outputFile.delete() }
                return CompressedMediaResult(
                    outputFile = outputFile,
                    mimeType = "video/mp4",
                    width = outW,
                    height = outH,
                    originalSizeBytes = originalSize,
                    compressedSizeBytes = originalSize,
                    skippedAlreadyOptimal = true,
                    actualFormatLabel = formatLabel,
                    usedLossyFallback = isVisuallyLosslessMode
                )
            }

            return CompressedMediaResult(
                outputFile = outputFile,
                mimeType = "video/mp4",
                width = outW,
                height = outH,
                originalSizeBytes = originalSize,
                compressedSizeBytes = outLen,
                actualFormatLabel = formatLabel,
                usedLossyFallback = isVisuallyLosslessMode
            )
        } catch (t: Throwable) {
            failed = true
            throw t
        } finally {
            runCatching { cachedGapFrames.forEach { if (!it.isRecycled) it.recycle() } }
            runCatching { aiInterpolator?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { muxer?.release() }
            runCatching { audioExtractor.release() }
            runCatching { frameSource.close() }
            if (failed) {
                runCatching { outputFile.delete() }
            }
        }
    }

    private fun computeTargetVideoBitrate(
        outW: Int,
        outH: Int,
        targetFps: Float,
        durationMs: Long,
        settings: MediaCompressionSettings,
        effectiveCodec: VideoCompressionCodec,
        audioBitrateBps: Int
    ): Int {
        val targetBytes = settings.targetSizeBytes
        if (targetBytes != null) {
            val durationSec = (durationMs / 1000.0).coerceAtLeast(0.5)
            val totalBps = (targetBytes * 8.0) / durationSec
            val audioAllowance = min(audioBitrateBps.toDouble(), totalBps * 0.25)
            return ((totalBps - audioAllowance) * 0.94)
                .roundToInt()
                .coerceIn(80_000, 18_000_000)
        }
        val qFactor = 0.05 + (settings.qualityPercent.coerceIn(10, 100) / 100.0) * 0.16
        val codecEfficiency = effectiveCodec.bppEfficiencyFactor
        return (outW.toDouble() * outH.toDouble() * targetFps.toDouble() * qFactor * codecEfficiency)
            .roundToInt()
            .coerceIn(100_000, 20_000_000)
    }

    private fun configureVideoEncoder(
        candidates: List<Pair<String, MediaFormat>>
    ): Pair<MediaCodec, String> {
        var lastError: Throwable? = null
        for ((mime, format) in candidates) {
            val encoder = runCatching { MediaCodec.createEncoderByType(mime) }.getOrNull() ?: continue
            try {
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                return encoder to mime
            } catch (t: Throwable) {
                lastError = t
                runCatching { encoder.release() }
            }
        }
        throw IOException("No compatible video encoder found for H.265/H.264.", lastError)
    }

    private fun fillCodecInputFromBitmap(
        codec: MediaCodec,
        inputIndex: Int,
        bitmap: Bitmap,
        width: Int,
        height: Int,
        argbScratch: IntArray,
        yRowScratch: ByteArray,
        nv12Scratch: ByteArray
    ): Int {
        bitmap.getPixels(argbScratch, 0, width, 0, 0, width, height)

        val image: Image? = runCatching { codec.getInputImage(inputIndex) }.getOrNull()
        if (image != null && image.planes.size >= 3) {
            writeArgbToYuv420Image(argbScratch, width, height, image, yRowScratch)
            return codec.getInputBuffer(inputIndex)?.capacity() ?: (width * height * 3 / 2)
        }

        val buffer = codec.getInputBuffer(inputIndex)
            ?: throw IOException("Unable to acquire MediaCodec input buffer.")
        buffer.clear()
        argbToNv12(argbScratch, width, height, nv12Scratch)
        val writeLen = min(nv12Scratch.size, buffer.remaining())
        buffer.put(nv12Scratch, 0, writeLen)
        return writeLen
    }

    private fun writeArgbToYuv420Image(
        argb: IntArray,
        width: Int,
        height: Int,
        image: Image,
        yRowScratch: ByteArray
    ) {
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixStride = yPlane.pixelStride
        val uvRowStride = uPlane.rowStride
        val uvPixStride = uPlane.pixelStride

        for (j in 0 until height) {
            val yRowOffset = j * yRowStride
            val rowStart = j * width
            if (yPixStride == 1 && yRowOffset + width <= yBuf.limit()) {
                for (i in 0 until width) {
                    val px = argb[rowStart + i]
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                    yRowScratch[i] = y.coerceIn(0, 255).toByte()
                }
                yBuf.position(yRowOffset)
                yBuf.put(yRowScratch, 0, width)
            } else {
                for (i in 0 until width) {
                    val yIdx = yRowOffset + i * yPixStride
                    if (yIdx >= yBuf.limit()) break
                    val px = argb[rowStart + i]
                    val r = (px ushr 16) and 0xFF
                    val g = (px ushr 8) and 0xFF
                    val b = px and 0xFF
                    val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                    yBuf.put(yIdx, y.coerceIn(0, 255).toByte())
                }
            }

            if ((j and 1) == 0) {
                val nextRowStart = min(j + 1, height - 1) * width
                val uvRowOffset = (j shr 1) * uvRowStride
                var i = 0
                while (i < width) {
                    val i1 = min(i + 1, width - 1)
                    val p00 = argb[rowStart + i]
                    val p01 = argb[rowStart + i1]
                    val p10 = argb[nextRowStart + i]
                    val p11 = argb[nextRowStart + i1]

                    // 2x2 box-averaged RGB eliminates chroma aliasing on sharp edges
                    val r = (((p00 ushr 16) and 0xFF) + ((p01 ushr 16) and 0xFF) +
                        ((p10 ushr 16) and 0xFF) + ((p11 ushr 16) and 0xFF) + 2) ushr 2
                    val g = (((p00 ushr 8) and 0xFF) + ((p01 ushr 8) and 0xFF) +
                        ((p10 ushr 8) and 0xFF) + ((p11 ushr 8) and 0xFF) + 2) ushr 2
                    val b = ((p00 and 0xFF) + (p01 and 0xFF) +
                        (p10 and 0xFF) + (p11 and 0xFF) + 2) ushr 2

                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    val uvIdx = uvRowOffset + (i shr 1) * uvPixStride
                    if (uvIdx < uBuf.limit()) uBuf.put(uvIdx, u.coerceIn(0, 255).toByte())
                    if (uvIdx < vBuf.limit()) vBuf.put(uvIdx, v.coerceIn(0, 255).toByte())
                    i += 2
                }
            }
        }
    }

    private fun argbToNv12(argb: IntArray, width: Int, height: Int, yuvOut: ByteArray) {
        val frameSize = width * height
        var yIndex = 0
        var uvIndex = frameSize

        for (j in 0 until height) {
            val rowStart = j * width
            for (i in 0 until width) {
                val px = argb[rowStart + i]
                val r = (px ushr 16) and 0xFF
                val g = (px ushr 8) and 0xFF
                val b = px and 0xFF
                val y = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yuvOut[yIndex++] = y.coerceIn(0, 255).toByte()
            }

            if ((j and 1) == 0) {
                val nextRowStart = min(j + 1, height - 1) * width
                var i = 0
                while (i < width && uvIndex + 1 < yuvOut.size) {
                    val i1 = min(i + 1, width - 1)
                    val p00 = argb[rowStart + i]
                    val p01 = argb[rowStart + i1]
                    val p10 = argb[nextRowStart + i]
                    val p11 = argb[nextRowStart + i1]

                    val r = (((p00 ushr 16) and 0xFF) + ((p01 ushr 16) and 0xFF) +
                        ((p10 ushr 16) and 0xFF) + ((p11 ushr 16) and 0xFF) + 2) ushr 2
                    val g = (((p00 ushr 8) and 0xFF) + ((p01 ushr 8) and 0xFF) +
                        ((p10 ushr 8) and 0xFF) + ((p11 ushr 8) and 0xFF) + 2) ushr 2
                    val b = ((p00 and 0xFF) + (p01 and 0xFF) +
                        (p10 and 0xFF) + (p11 and 0xFF) + 2) ushr 2

                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    yuvOut[uvIndex++] = u.coerceIn(0, 255).toByte()
                    yuvOut[uvIndex++] = v.coerceIn(0, 255).toByte()
                    i += 2
                }
            }
        }
    }
}
