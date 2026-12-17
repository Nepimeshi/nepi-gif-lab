package com.example.engine

import android.graphics.Color
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class SeamlessLoopStatus {
    FOUND,
    BEST_CANDIDATE,
    NOT_FOUND,
    INTERRUPTED,
    FAILED
}

data class SeamlessLoopResult(
    val status: SeamlessLoopStatus,
    val requestedStartMs: Long,
    val requestedMinEndMs: Long,
    val authoritativeStartPtsUs: Long? = null,
    val detectedLoopStartNextCyclePtsUs: Long? = null,
    val detectedEndMs: Long? = null,
    val extensionMs: Long = 0L,
    val visualSimilarity: Float = 0f,
    val bestCandidatePtsUs: Long? = null,
    val bestCandidateEndMs: Long? = null,
    val bestCandidateSimilarity: Float = 0f,
    val message: String? = null
)

data class PreparedAnimationSequence(
    val effectiveSettings: GifConversionSettings,
    val schedule: FrameSchedule,
    val loopResult: SeamlessLoopResult?
)

/**
 * Format-independent pipeline step that prepares a verified frame schedule for BOTH GIF
 * ([GifConversionEngine]) and Animated WebP ([WebPConversionEngine]), as well as live preview
 * and file-size estimators.
 */
object AnimationSequenceResolver {

    suspend fun prepareForEncoding(
        frameSource: VideoFrameSource,
        settings: GifConversionSettings,
        shouldContinue: () -> Boolean = { true }
    ): PreparedAnimationSequence {
        val clean = settings.sanitized()
        val metadata = frameSource.metadata

        if (!clean.seamlessLoopEnabled) {
            val manualEndMs = if (clean.trimEndMs > 0L) clean.trimEndMs else metadata.durationMs
            val schedule = GifGeometryCalculator.buildFrameSchedule(
                trimStartMs = clean.trimStartMs,
                trimEndMs = manualEndMs,
                videoDurationMs = metadata.durationMs,
                fps = clean.fps,
                speed = clean.speed,
                reverse = clean.reverse,
                pingPong = clean.pingPong,
                useOriginalFps = clean.useOriginalFps,
                sourceFps = metadata.frameRate,
                sourceFrameTimestampsUs = metadata.frameTimestampsUs,
                sourceFrameDelaysMs = metadata.frameDelaysMs
            )
            return PreparedAnimationSequence(
                effectiveSettings = clean.copy(trimEndMs = manualEndMs),
                schedule = schedule,
                loopResult = null
            )
        }

        // Reuse pre-verified loop boundary if already resolved for the exact settings
        if (clean.seamlessLoopResolved) {
            val authStartUs = clean.seamlessLoopStartPtsUs
            val loopEndUs = clean.seamlessLoopEndPtsUs
            val hasValidFoundBoundary = loopEndUs != null &&
                loopEndUs > ((authStartUs ?: (clean.trimStartMs * 1000L)) + 20_000L)
            val manualEndMs = if (clean.trimEndMs > 0L) clean.trimEndMs else metadata.durationMs
            val schedule = GifGeometryCalculator.buildFrameSchedule(
                trimStartMs = clean.trimStartMs,
                trimEndMs = manualEndMs,
                videoDurationMs = metadata.durationMs,
                fps = clean.fps,
                speed = clean.speed,
                reverse = clean.reverse,
                pingPong = clean.pingPong,
                useOriginalFps = clean.useOriginalFps,
                sourceFps = metadata.frameRate,
                sourceFrameTimestampsUs = metadata.frameTimestampsUs,
                sourceFrameDelaysMs = metadata.frameDelaysMs,
                authoritativeStartUs = if (hasValidFoundBoundary) authStartUs else null,
                loopEndExclusiveUs = if (hasValidFoundBoundary) loopEndUs else null
            )
            return PreparedAnimationSequence(
                effectiveSettings = clean,
                schedule = schedule,
                loopResult = if (hasValidFoundBoundary) {
                    val endMs = clean.seamlessLoopEndMs ?: (((loopEndUs ?: 0L) + 500L) / 1000L)
                    SeamlessLoopResult(
                        status = SeamlessLoopStatus.FOUND,
                        requestedStartMs = clean.trimStartMs,
                        requestedMinEndMs = manualEndMs,
                        authoritativeStartPtsUs = authStartUs,
                        detectedLoopStartNextCyclePtsUs = loopEndUs,
                        detectedEndMs = endMs,
                        extensionMs = (endMs - manualEndMs).coerceAtLeast(0L),
                        message = "Seamless loop verified"
                    )
                } else {
                    SeamlessLoopResult(
                        status = SeamlessLoopStatus.NOT_FOUND,
                        requestedStartMs = clean.trimStartMs,
                        requestedMinEndMs = manualEndMs,
                        authoritativeStartPtsUs = authStartUs,
                        message = "Manual endpoint preserved"
                    )
                }
            )
        }

        val detected = SeamlessLoopDetector.detect(
            frameSource = frameSource,
            settings = clean,
            shouldContinue = shouldContinue
        )
        if (detected.status == SeamlessLoopStatus.INTERRUPTED) {
            throw CancellationException("Seamless loop detection interrupted.")
        }

        val resolvedSettings = if (detected.status == SeamlessLoopStatus.FOUND &&
            detected.detectedLoopStartNextCyclePtsUs != null
        ) {
            clean.copy(
                seamlessLoopStartPtsUs = detected.authoritativeStartPtsUs,
                seamlessLoopEndPtsUs = detected.detectedLoopStartNextCyclePtsUs,
                seamlessLoopEndMs = detected.detectedEndMs,
                seamlessLoopResolved = true
            )
        } else {
            clean.copy(
                seamlessLoopStartPtsUs = detected.authoritativeStartPtsUs,
                seamlessLoopEndPtsUs = null,
                seamlessLoopEndMs = null,
                seamlessLoopResolved = true
            )
        }

        val manualEndMs = if (clean.trimEndMs > 0L) clean.trimEndMs else metadata.durationMs
        val schedule = GifGeometryCalculator.buildFrameSchedule(
            trimStartMs = clean.trimStartMs,
            trimEndMs = manualEndMs,
            videoDurationMs = metadata.durationMs,
            fps = clean.fps,
            speed = clean.speed,
            reverse = clean.reverse,
            pingPong = clean.pingPong,
            useOriginalFps = clean.useOriginalFps,
            sourceFps = metadata.frameRate,
            sourceFrameTimestampsUs = metadata.frameTimestampsUs,
            sourceFrameDelaysMs = metadata.frameDelaysMs,
            authoritativeStartUs = if (detected.status == SeamlessLoopStatus.FOUND) detected.authoritativeStartPtsUs else null,
            loopEndExclusiveUs = if (detected.status == SeamlessLoopStatus.FOUND) detected.detectedLoopStartNextCyclePtsUs else null
        )

        return PreparedAnimationSequence(
            effectiveSettings = resolvedSettings,
            schedule = schedule,
            loopResult = detected
        )
    }

    /**
     * Synchronous helper for UI / Preview / Estimators using already-resolved [GifConversionSettings].
     */
    fun buildResolvedSchedule(
        metadata: VideoMetadata,
        settings: GifConversionSettings
    ): FrameSchedule {
        val clean = settings.sanitized()
        val manualEndMs = if (clean.trimEndMs > 0L) clean.trimEndMs else metadata.durationMs
        val useLoopPts = clean.seamlessLoopEnabled &&
            clean.seamlessLoopEndPtsUs != null &&
            clean.seamlessLoopEndPtsUs > ((clean.seamlessLoopStartPtsUs ?: (clean.trimStartMs * 1000L)) + 20_000L)

        return GifGeometryCalculator.buildFrameSchedule(
            trimStartMs = clean.trimStartMs,
            trimEndMs = manualEndMs,
            videoDurationMs = metadata.durationMs,
            fps = clean.fps,
            speed = clean.speed,
            reverse = clean.reverse,
            pingPong = clean.pingPong,
            useOriginalFps = clean.useOriginalFps,
            sourceFps = metadata.frameRate,
            sourceFrameTimestampsUs = metadata.frameTimestampsUs,
            sourceFrameDelaysMs = metadata.frameDelaysMs,
            authoritativeStartUs = if (useLoopPts) clean.seamlessLoopStartPtsUs else null,
            loopEndExclusiveUs = if (useLoopPts) clean.seamlessLoopEndPtsUs else null
        )
    }
}

/**
 * Simple, direct single-frame visual similarity loop detector.
 *
 * 1. Decodes the exact starting frame at [GifConversionSettings.trimStartMs], applies crop/rotation,
 *    and builds a normalized visual signature.
 * 2. Scans every decoded frame forward from [GifConversionSettings.trimEndMs] (minimum end).
 * 3. Uses fast downscaled SSIM + YCbCr/Alpha comparison on every frame, and higher-accuracy
 *    comparison on promising candidates.
 * 4. Stops immediately at the FIRST frame that satisfies the similarity threshold and excludes it
 *    from the exported sequence to avoid duplicating it at the loop boundary.
 * 5. If no frame meets the threshold, reports [SeamlessLoopStatus.BEST_CANDIDATE] with the most
 *    similar frame encountered so the user can inspect and preview it.
 */
object SeamlessLoopDetector {

    private const val FAST_ANALYSIS_EDGE = 48
    private const val ACCURATE_ANALYSIS_EDGE = 96
    private const val MIN_ANALYSIS_EDGE = 16
    private const val PROMISING_FAST_SIM = 0.70f
    private const val STRICT_SIM_THRESHOLD = 0.84f
    private const val STRICT_MAX_BLOCK_ERR = 0.28f
    private const val STRICT_MIN_WORST_SSIM = 0.45f
    private const val RELAXED_SIM_THRESHOLD = 0.74f
    private const val RELAXED_MAX_BLOCK_ERR = 0.36f
    private const val RELAXED_MIN_WORST_SSIM = 0.35f

    private data class GridLayout(
        val cols: Int,
        val rows: Int,
        val blockCount: Int
    )

    private class FrameSignature(
        val ptsUs: Long,
        val width: Int,
        val height: Int,
        val y: FloatArray,
        val cb: FloatArray,
        val cr: FloatArray,
        val alpha: FloatArray?,
        val blockMeanY: FloatArray,
        val blockVarY: FloatArray
    )

    private data class VisualMetrics(
        val combinedSim: Float,
        val worstBlocksSsim: Float,
        val maxBlockErr: Float
    )

    suspend fun detect(
        frameSource: VideoFrameSource,
        settings: GifConversionSettings,
        shouldContinue: () -> Boolean = { true }
    ): SeamlessLoopResult = withContext(Dispatchers.Default) {
        val clean = settings.sanitized()
        val metadata = frameSource.metadata
        val totalDurationMs = metadata.durationMs
        val reqStartMs = clean.trimStartMs.coerceIn(0L, (totalDurationMs - 50L).coerceAtLeast(0L))
        val reqMinEndMs = (if (clean.trimEndMs > reqStartMs) clean.trimEndMs else totalDurationMs)
            .coerceIn((reqStartMs + 50L).coerceAtMost(totalDurationMs), totalDurationMs)

        if (totalDurationMs < 100L || metadata.orientedWidth <= 0 || metadata.orientedHeight <= 0) {
            return@withContext SeamlessLoopResult(
                status = SeamlessLoopStatus.FAILED,
                requestedStartMs = reqStartMs,
                requestedMinEndMs = reqMinEndMs,
                message = "Video metadata is invalid or duration is too short for loop detection."
            )
        }

        try {
            coroutineContext.ensureActive()
            if (!shouldContinue()) {
                return@withContext interruptedResult(reqStartMs, reqMinEndMs)
            }

            val outputDims = GifGeometryCalculator.calculateOutputDimensions(
                orientedSourceWidth = metadata.orientedWidth,
                orientedSourceHeight = metadata.orientedHeight,
                settings = clean
            )
            val fastDims = computeAnalysisDimensions(outputDims, FAST_ANALYSIS_EDGE)
            val accurateDims = computeAnalysisDimensions(outputDims, ACCURATE_ANALYSIS_EDGE)
            val fastGrid = computeGridLayout(fastDims.width, fastDims.height)
            val accurateGrid = computeGridLayout(accurateDims.width, accurateDims.height)
            val fastDecodeEdge = computeAnalysisDecodeEdge(metadata, clean, fastDims.width, fastDims.height)
            val accurateDecodeEdge = computeAnalysisDecodeEdge(metadata, clean, accurateDims.width, accurateDims.height)

            // 1. Capture exact starting reference frame & authoritative PTS
            val refFast = extractSignature(
                frameSource = frameSource,
                requestTimeUs = reqStartMs * 1000L,
                settings = clean,
                analysisDims = fastDims,
                decodeEdge = fastDecodeEdge,
                grid = fastGrid
            ) ?: return@withContext SeamlessLoopResult(
                status = SeamlessLoopStatus.FAILED,
                requestedStartMs = reqStartMs,
                requestedMinEndMs = reqMinEndMs,
                message = "Unable to decode starting reference frame."
            )

            val totalDurationUs = totalDurationMs * 1000L
            val startPtsUs = refFast.ptsUs.coerceIn(0L, (totalDurationUs - 20_000L).coerceAtLeast(0L))
            val minEndUs = max(reqMinEndMs * 1000L, startPtsUs + 40_000L)

            val allTimelinePtsUs = buildTimelinePtsUs(metadata, totalDurationUs)
            val candidatePool = allTimelinePtsUs.filter { it in minEndUs..totalDurationUs }
            if (candidatePool.isEmpty()) {
                return@withContext SeamlessLoopResult(
                    status = SeamlessLoopStatus.NOT_FOUND,
                    requestedStartMs = reqStartMs,
                    requestedMinEndMs = reqMinEndMs,
                    authoritativeStartPtsUs = startPtsUs,
                    message = "No candidate frames available after minimum end timestamp."
                )
            }

            var refAccurate: FrameSignature? = null
            var bestCandidatePtsUs: Long? = null
            var bestCandidateSim = -1f
            var bestRelaxedPtsUs: Long? = null
            var bestRelaxedSim = -1f

            // 2. Compare every decoded frame forward from requested minimum end
            for (candUs in candidatePool) {
                coroutineContext.ensureActive()
                if (!shouldContinue()) {
                    return@withContext interruptedResult(reqStartMs, reqMinEndMs, startPtsUs)
                }

                val candFast = extractSignature(
                    frameSource = frameSource,
                    requestTimeUs = candUs,
                    settings = clean,
                    analysisDims = fastDims,
                    decodeEdge = fastDecodeEdge,
                    grid = fastGrid
                ) ?: continue

                val fastVis = computeVisualMetrics(refFast, candFast, fastGrid)
                if (fastVis.combinedSim > bestCandidateSim) {
                    bestCandidateSim = fastVis.combinedSim
                    bestCandidatePtsUs = candFast.ptsUs
                }

                // 3. Perform higher-accuracy comparison on promising candidates
                if (fastVis.combinedSim >= PROMISING_FAST_SIM) {
                    val refAcc = refAccurate ?: extractSignature(
                        frameSource = frameSource,
                        requestTimeUs = startPtsUs,
                        settings = clean,
                        analysisDims = accurateDims,
                        decodeEdge = accurateDecodeEdge,
                        grid = accurateGrid
                    )?.also { refAccurate = it }

                    val accVis = if (refAcc != null) {
                        val candAcc = extractSignature(
                            frameSource = frameSource,
                            requestTimeUs = candFast.ptsUs,
                            settings = clean,
                            analysisDims = accurateDims,
                            decodeEdge = accurateDecodeEdge,
                            grid = accurateGrid
                        )
                        if (candAcc != null) computeVisualMetrics(refAcc, candAcc, accurateGrid) else fastVis
                    } else {
                        fastVis
                    }

                    if (accVis.combinedSim > bestCandidateSim) {
                        bestCandidateSim = accVis.combinedSim
                        bestCandidatePtsUs = candFast.ptsUs
                    }

                    // 4a. Strict match: stop immediately at the FIRST frame that satisfies strict threshold
                    if (accVis.combinedSim >= STRICT_SIM_THRESHOLD &&
                        accVis.maxBlockErr <= STRICT_MAX_BLOCK_ERR &&
                        accVis.worstBlocksSsim >= STRICT_MIN_WORST_SSIM
                    ) {
                        val detectedEndMs = ((candFast.ptsUs + 500L) / 1000L).coerceIn(reqMinEndMs, totalDurationMs)
                        val extensionMs = (detectedEndMs - reqMinEndMs).coerceAtLeast(0L)
                        return@withContext SeamlessLoopResult(
                            status = SeamlessLoopStatus.FOUND,
                            requestedStartMs = reqStartMs,
                            requestedMinEndMs = reqMinEndMs,
                            authoritativeStartPtsUs = startPtsUs,
                            detectedLoopStartNextCyclePtsUs = candFast.ptsUs,
                            detectedEndMs = detectedEndMs,
                            extensionMs = extensionMs,
                            visualSimilarity = accVis.combinedSim,
                            bestCandidatePtsUs = candFast.ptsUs,
                            bestCandidateEndMs = detectedEndMs,
                            bestCandidateSimilarity = accVis.combinedSim,
                            message = if (extensionMs > 0L) {
                                "Matching frame found (+${StudioFormatters.formatDurationShort(extensionMs)})"
                            } else {
                                "Matching frame found at requested boundary"
                            }
                        )
                    }

                    // 4b. Adaptive relaxed match: track best candidate within validated relaxed limits
                    if (accVis.combinedSim >= RELAXED_SIM_THRESHOLD &&
                        accVis.maxBlockErr <= RELAXED_MAX_BLOCK_ERR &&
                        accVis.worstBlocksSsim >= RELAXED_MIN_WORST_SSIM &&
                        accVis.combinedSim > bestRelaxedSim
                    ) {
                        bestRelaxedSim = accVis.combinedSim
                        bestRelaxedPtsUs = candFast.ptsUs
                    }
                }
            }

            // 5a. If no strict match was found, accept best adaptive relaxed match if one qualified
            if (bestRelaxedPtsUs != null) {
                val detectedEndMs = ((bestRelaxedPtsUs + 500L) / 1000L).coerceIn(reqMinEndMs, totalDurationMs)
                val extensionMs = (detectedEndMs - reqMinEndMs).coerceAtLeast(0L)
                return@withContext SeamlessLoopResult(
                    status = SeamlessLoopStatus.FOUND,
                    requestedStartMs = reqStartMs,
                    requestedMinEndMs = reqMinEndMs,
                    authoritativeStartPtsUs = startPtsUs,
                    detectedLoopStartNextCyclePtsUs = bestRelaxedPtsUs,
                    detectedEndMs = detectedEndMs,
                    extensionMs = extensionMs,
                    visualSimilarity = bestRelaxedSim.coerceIn(0f, 1f),
                    bestCandidatePtsUs = bestRelaxedPtsUs,
                    bestCandidateEndMs = detectedEndMs,
                    bestCandidateSimilarity = bestRelaxedSim.coerceIn(0f, 1f),
                    message = if (extensionMs > 0L) {
                        "Adaptive match found (+${StudioFormatters.formatDurationShort(extensionMs)})"
                    } else {
                        "Adaptive match found at requested boundary"
                    }
                )
            }

            // 5b. No frame met acceptance criteria -> offer the most similar frame encountered
            if (bestCandidatePtsUs != null) {
                val bestEndMs = ((bestCandidatePtsUs + 500L) / 1000L).coerceIn(reqMinEndMs, totalDurationMs)
                val pct = (bestCandidateSim.coerceIn(0f, 1f) * 100f).roundToInt()
                return@withContext SeamlessLoopResult(
                    status = SeamlessLoopStatus.BEST_CANDIDATE,
                    requestedStartMs = reqStartMs,
                    requestedMinEndMs = reqMinEndMs,
                    authoritativeStartPtsUs = startPtsUs,
                    detectedLoopStartNextCyclePtsUs = null,
                    detectedEndMs = null,
                    extensionMs = 0L,
                    visualSimilarity = bestCandidateSim.coerceIn(0f, 1f),
                    bestCandidatePtsUs = bestCandidatePtsUs,
                    bestCandidateEndMs = bestEndMs,
                    bestCandidateSimilarity = bestCandidateSim.coerceIn(0f, 1f),
                    message = "No close match found. Best candidate at ${StudioFormatters.formatTimestamp(bestEndMs)} ($pct% similar)."
                )
            }

            SeamlessLoopResult(
                status = SeamlessLoopStatus.NOT_FOUND,
                requestedStartMs = reqStartMs,
                requestedMinEndMs = reqMinEndMs,
                authoritativeStartPtsUs = startPtsUs,
                message = "No frames could be compared after minimum end."
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            SeamlessLoopResult(
                status = SeamlessLoopStatus.FAILED,
                requestedStartMs = reqStartMs,
                requestedMinEndMs = reqMinEndMs,
                message = t.message?.takeIf { it.isNotBlank() } ?: "Loop search failed."
            )
        }
    }

    private fun interruptedResult(
        reqStartMs: Long,
        reqMinEndMs: Long,
        startPtsUs: Long? = null
    ) = SeamlessLoopResult(
        status = SeamlessLoopStatus.INTERRUPTED,
        requestedStartMs = reqStartMs,
        requestedMinEndMs = reqMinEndMs,
        authoritativeStartPtsUs = startPtsUs,
        message = "Loop search stopped; manual endpoint preserved."
    )

    private fun buildTimelinePtsUs(metadata: VideoMetadata, totalDurationUs: Long): List<Long> {
        val raw = metadata.frameTimestampsUs
        val intervalUs = if (metadata.frameRate > 0f) {
            (1_000_000.0 / metadata.frameRate.toDouble()).toLong().coerceIn(4_000L, 500_000L)
        } else {
            33_333L
        }
        if (raw.isEmpty()) {
            val count = ((totalDurationUs / intervalUs).toInt() + 1).coerceIn(1, 200_000)
            return List(count) { idx -> (idx.toLong() * intervalUs).coerceAtMost(totalDurationUs) }
        }
        val lastRaw = raw.last()
        if (totalDurationUs - lastRaw <= intervalUs * 2L) {
            return raw
        }
        val extended = ArrayList<Long>(raw.size + 1024)
        extended.addAll(raw)
        var t = lastRaw + intervalUs
        while (t < totalDurationUs) {
            extended.add(t)
            t += intervalUs
        }
        return extended
    }

    private fun computeAnalysisDimensions(outputDims: OutputDimensions, maxAnalysisEdge: Int): OutputDimensions {
        val maxEdge = max(outputDims.width, outputDims.height).coerceAtLeast(2)
        if (maxEdge <= maxAnalysisEdge) {
            return OutputDimensions(outputDims.width.coerceAtLeast(8), outputDims.height.coerceAtLeast(8))
        }
        val scale = maxAnalysisEdge.toDouble() / maxEdge.toDouble()
        val w = (outputDims.width * scale).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, maxAnalysisEdge)
        val h = (outputDims.height * scale).roundToInt().coerceIn(MIN_ANALYSIS_EDGE, maxAnalysisEdge)
        return OutputDimensions(w, h)
    }

    private fun computeAnalysisDecodeEdge(
        metadata: VideoMetadata,
        settings: GifConversionSettings,
        analysisW: Int,
        analysisH: Int
    ): Int? {
        val isGifOrWebp = metadata.isGifInput || metadata.isWebPInput
        if (isGifOrWebp) return null
        val nativeMax = max(metadata.orientedWidth, metadata.orientedHeight).coerceAtLeast(2)
        if (!settings.cropRect.isFullFrame()) {
            val minFrac = min(settings.cropRect.widthFraction, settings.cropRect.heightFraction).coerceAtLeast(0.05f)
            val needed = (max(analysisW, analysisH) * 2 / minFrac).roundToInt()
            return needed.coerceIn(128.coerceAtMost(nativeMax), nativeMax)
        }
        return (max(analysisW, analysisH) * 2).coerceIn(128.coerceAtMost(nativeMax), nativeMax)
    }

    private fun computeGridLayout(width: Int, height: Int): GridLayout {
        val cols = (width / 8).coerceIn(2, 8)
        val rows = (height / 8).coerceIn(2, 8)
        return GridLayout(cols = cols, rows = rows, blockCount = cols * rows)
    }

    private fun extractSignature(
        frameSource: VideoFrameSource,
        requestTimeUs: Long,
        settings: GifConversionSettings,
        analysisDims: OutputDimensions,
        decodeEdge: Int?,
        grid: GridLayout
    ): FrameSignature? {
        val decoded = frameSource.getFrameWithTimestampAtTimeUs(requestTimeUs, decodeEdge) ?: return null
        val raw = decoded.bitmap
        val transformed = try {
            FrameTransformer.transformFrame(
                source = raw,
                extraRotationDegrees = settings.rotationDegrees,
                cropRect = settings.cropRect,
                targetWidth = analysisDims.width,
                targetHeight = analysisDims.height,
                highQualityDownscale = true
            )
        } finally {
            if (!raw.isRecycled) raw.recycle()
        }

        val w = transformed.width
        val h = transformed.height
        val n = w * h
        val pixels = IntArray(n)
        try {
            transformed.getPixels(pixels, 0, w, 0, 0, w, h)
        } finally {
            if (!transformed.isRecycled) transformed.recycle()
        }

        val yArr = FloatArray(n)
        val cbArr = FloatArray(n)
        val crArr = FloatArray(n)
        var hasAlpha = false
        for (p in pixels) {
            if (((p ushr 24) and 0xFF) < 252) {
                hasAlpha = true
                break
            }
        }
        val alphaArr = if (hasAlpha) FloatArray(n) else null

        for (i in 0 until n) {
            val c = pixels[i]
            val a = ((c ushr 24) and 0xFF).toFloat()
            val r = Color.red(c).toFloat()
            val g = Color.green(c).toFloat()
            val b = Color.blue(c).toFloat()
            val scale = if (hasAlpha) a / 255f else 1f
            val pr = r * scale
            val pg = g * scale
            val pb = b * scale

            yArr[i] = 0.299f * pr + 0.587f * pg + 0.114f * pb
            cbArr[i] = 128f - 0.168736f * pr - 0.331264f * pg + 0.5f * pb
            crArr[i] = 128f + 0.5f * pr - 0.418688f * pg - 0.081312f * pb
            alphaArr?.set(i, a)
        }

        val blockMeans = FloatArray(grid.blockCount)
        val blockVars = FloatArray(grid.blockCount)
        for (by in 0 until grid.rows) {
            val yStart = (by * h) / grid.rows
            val yEnd = (((by + 1) * h) / grid.rows).coerceAtLeast(yStart + 1)
            for (bx in 0 until grid.cols) {
                val xStart = (bx * w) / grid.cols
                val xEnd = (((bx + 1) * w) / grid.cols).coerceAtLeast(xStart + 1)
                var sum = 0f
                var sumSq = 0f
                var cnt = 0
                for (yy in yStart until yEnd) {
                    val rowOff = yy * w
                    for (xx in xStart until xEnd) {
                        val luma = yArr[rowOff + xx]
                        sum += luma
                        sumSq += luma * luma
                        cnt++
                    }
                }
                val bIdx = by * grid.cols + bx
                val mean = sum / cnt.coerceAtLeast(1)
                val variance = (sumSq / cnt.coerceAtLeast(1) - mean * mean).coerceAtLeast(0f)
                blockMeans[bIdx] = mean
                blockVars[bIdx] = variance
            }
        }

        return FrameSignature(
            ptsUs = decoded.presentationTimeUs,
            width = w,
            height = h,
            y = yArr,
            cb = cbArr,
            cr = crArr,
            alpha = alphaArr,
            blockMeanY = blockMeans,
            blockVarY = blockVars
        )
    }

    private fun computeVisualMetrics(
        a: FrameSignature,
        b: FrameSignature,
        grid: GridLayout
    ): VisualMetrics {
        val w = a.width
        val h = a.height
        val n = w * h
        var sumAbsY = 0f
        var sumAbsChroma = 0f
        var sumAbsAlpha = 0f
        val aAlpha = a.alpha
        val bAlpha = b.alpha

        for (i in 0 until n) {
            sumAbsY += abs(a.y[i] - b.y[i])
            sumAbsChroma += abs(a.cb[i] - b.cb[i]) + abs(a.cr[i] - b.cr[i])
            if (aAlpha != null || bAlpha != null) {
                val aa = aAlpha?.get(i) ?: 255f
                val ba = bAlpha?.get(i) ?: 255f
                sumAbsAlpha += abs(aa - ba)
            }
        }

        val maeY = sumAbsY / (n * 255f)
        val maeChroma = sumAbsChroma / (n * 2f * 255f)
        val maeAlpha = if (aAlpha != null || bAlpha != null) sumAbsAlpha / (n * 255f) else 0f

        val c1 = (0.01f * 255f) * (0.01f * 255f)
        val c2 = (0.03f * 255f) * (0.03f * 255f)

        val blockSsims = FloatArray(grid.blockCount)
        var maxBlockErr = 0f
        var ssimSum = 0f

        for (by in 0 until grid.rows) {
            val yStart = (by * h) / grid.rows
            val yEnd = (((by + 1) * h) / grid.rows).coerceAtLeast(yStart + 1)
            for (bx in 0 until grid.cols) {
                val xStart = (bx * w) / grid.cols
                val xEnd = (((bx + 1) * w) / grid.cols).coerceAtLeast(xStart + 1)
                val bIdx = by * grid.cols + bx
                val muA = a.blockMeanY[bIdx]
                val muB = b.blockMeanY[bIdx]
                val varA = a.blockVarY[bIdx]
                val varB = b.blockVarY[bIdx]

                var sumProd = 0f
                var bErrSum = 0f
                var cnt = 0
                for (yy in yStart until yEnd) {
                    val rowOff = yy * w
                    for (xx in xStart until xEnd) {
                        val idx = rowOff + xx
                        val ya = a.y[idx]
                        val yb = b.y[idx]
                        sumProd += (ya - muA) * (yb - muB)
                        var err = abs(ya - yb) + 0.5f * (abs(a.cb[idx] - b.cb[idx]) + abs(a.cr[idx] - b.cr[idx]))
                        if (aAlpha != null || bAlpha != null) {
                            val aa = aAlpha?.get(idx) ?: 255f
                            val ba = bAlpha?.get(idx) ?: 255f
                            err += abs(aa - ba)
                        }
                        bErrSum += err
                        cnt++
                    }
                }
                val covAB = sumProd / cnt.coerceAtLeast(1)
                val ssim = (((2f * muA * muB + c1) * (2f * covAB + c2)) /
                    ((muA * muA + muB * muB + c1) * (varA + varB + c2))).coerceIn(0f, 1f)
                blockSsims[bIdx] = ssim
                ssimSum += ssim

                val blockErr = (bErrSum / (cnt.coerceAtLeast(1) * 255f))
                if (blockErr > maxBlockErr) maxBlockErr = blockErr
            }
        }

        val meanSsim = ssimSum / grid.blockCount.coerceAtLeast(1)
        blockSsims.sort()
        val worstCount = max(1, grid.blockCount / 8)
        var worstSum = 0f
        for (i in 0 until worstCount) {
            worstSum += blockSsims[i]
        }
        val worstBlocksSsim = worstSum / worstCount

        val colorSim = (1f - (maeY * 0.55f + maeChroma * 0.25f + maeAlpha * 0.20f) * 3.0f).coerceIn(0f, 1f)
        val peakErrPenalty = (1f - maxBlockErr * 1.8f).coerceIn(0f, 1f)
        val structuralSim = (meanSsim * 0.65f + worstBlocksSsim * 0.35f).coerceIn(0f, 1f)
        val combined = (0.45f * structuralSim + 0.35f * colorSim + 0.20f * peakErrPenalty).coerceIn(0f, 1f)

        return VisualMetrics(
            combinedSim = combined,
            worstBlocksSsim = worstBlocksSsim,
            maxBlockErr = maxBlockErr
        )
    }
}
