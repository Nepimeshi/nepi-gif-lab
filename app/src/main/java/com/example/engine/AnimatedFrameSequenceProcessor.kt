package com.example.engine

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlin.math.roundToLong

data class TimedBitmapFrame(
    val bitmap: Bitmap,
    val durationMs: Long,
    val isInterpolated: Boolean = false
)

data class LoopRepairResult(
    val frames: List<TimedBitmapFrame>,
    val generatedCount: Int,
    val transitionMad: Float,
    val hasArtifactWarning: Boolean
)

/**
 * Post-encode verification result for AI Loop Repair.
 * Must only be marked passed after decoding the exported GIF/WebP and comparing
 * the composited first and final displayed frames pixel-for-pixel.
 */
data class LoopRepairVerificationResult(
    val aiTransitionVerified: Boolean,
    val endpointsPixelIdentical: Boolean,
    val hasArtifactWarning: Boolean = false
) {
    val exportVerificationPassed: Boolean
        get() = aiTransitionVerified && endpointsPixelIdentical
}

/**
 * Shared in-memory cache for the AI-repaired frame sequence so the source-video/WebM preview,
 * GIF/WebP preview, and final export all consume the exact same generated frames without
 * re-running RIFE inference.
 */
object RepairedLoopPreviewCache {
    private var cachedKey: String? = null
    private var cachedResult: LoopRepairResult? = null

    fun buildKey(
        sourceId: String,
        settings: GifConversionSettings
    ): String {
        val s = settings.sanitized()
        return "$sourceId|${s.trimStartMs}|${s.effectiveTrimEndMs}|${s.cropRect}|${s.outputFormat}|${s.aiLoopRepairEnabled}|${s.aiSmoothMotionEnabled}|${s.smoothMotionMode}"
    }

    @Synchronized
    fun get(key: String): LoopRepairResult? = if (cachedKey == key) cachedResult else null

    @Synchronized
    fun put(key: String, result: LoopRepairResult) {
        if (cachedKey != key) {
            clear()
        }
        cachedKey = key
        cachedResult = result
    }

    @Synchronized
    fun clear() {
        cachedResult = null
        cachedKey = null
    }
}

/**
 * Shared post-extraction processor for GIF and Animated WebP frame sequences.
 * Applies AI Smooth Motion and AI Loop Repair using the shared RIFE 4.9 ONNX engine.
 */
object AnimatedFrameSequenceProcessor {

    private const val LOOP_ARTIFACT_MAD_WARNING_THRESHOLD = 0.28f

    suspend fun applyAiEnhancements(
        context: Context,
        frames: List<TimedBitmapFrame>,
        settings: GifConversionSettings,
        sourceFps: Float = 15f,
        onProgress: (Float) -> Unit = {}
    ): LoopRepairResult {
        if (frames.isEmpty()) {
            return LoopRepairResult(frames, 0, 0f, false)
        }
        val needsSmooth = settings.aiSmoothMotionEnabled && settings.smoothMotionMode != SmoothMotionMode.OFF
        val needsLoopRepair = settings.aiLoopRepairEnabled && frames.size >= 2
        if (!needsSmooth && !needsLoopRepair) {
            return LoopRepairResult(frames, 0, 0f, false)
        }

        val modelManager = InterpolationModelManager(context)
        if (!modelManager.isModelReady()) {
            val downloadResult = modelManager.ensureModelDownloaded()
            if (downloadResult.isFailure) {
                throw IllegalStateException(
                    "RIFE 4.9 model is not downloaded. Please download it in Settings or retry.",
                    downloadResult.exceptionOrNull()
                )
            }
        }

        val interpolator = Rife49OnnxInterpolator(modelManager.modelFile)
        try {
            var current = frames
            var generatedCount = 0

            if (needsSmooth && current.size >= 2) {
                val intermediatePerGap = resolveIntermediateCount(settings, sourceFps)
                if (intermediatePerGap > 0) {
                    val smoothed = ArrayList<TimedBitmapFrame>(current.size * (intermediatePerGap + 1))
                    val totalGaps = current.size - 1
                    for (i in 0 until totalGaps) {
                        coroutineContext.ensureActive()
                        val f0 = current[i]
                        val f1 = current[i + 1]
                        val totalDuration = f0.durationMs.coerceAtLeast(10L)
                        val subCount = intermediatePerGap + 1
                        val perFrameMs = (totalDuration.toDouble() / subCount.toDouble()).roundToLong().coerceAtLeast(10L)
                        smoothed.add(f0.copy(durationMs = perFrameMs))

                        val mids = InterpolationScheduler.interpolateBetween(
                            interpolator = interpolator,
                            frame0 = f0.bitmap,
                            frame1 = f1.bitmap,
                            intermediateCount = intermediatePerGap
                        )
                        for (mid in mids) {
                            smoothed.add(TimedBitmapFrame(mid, perFrameMs, isInterpolated = true))
                            generatedCount++
                        }
                        onProgress((i + 1).toFloat() / totalGaps.toFloat() * if (needsLoopRepair) 0.8f else 1f)
                    }
                    smoothed.add(current.last())
                    current = smoothed
                }
            }

            var transitionMad = 0f
            var hasArtifactWarning = false
            if (needsLoopRepair && current.size >= 2) {
                coroutineContext.ensureActive()
                val lastFrame = current.last()
                val firstFrame = current.first()
                transitionMad = InterpolationScheduler.computeMeanAbsoluteDifference(
                    lastFrame.bitmap,
                    firstFrame.bitmap
                )
                hasArtifactWarning = transitionMad >= LOOP_ARTIFACT_MAD_WARNING_THRESHOLD

                val effectiveOutputFps = if (settings.useOriginalFps) {
                    sourceFps.coerceAtLeast(10f)
                } else {
                    settings.fps.coerceAtLeast(10f)
                }
                val transitionFrameMs = (1000.0 / effectiveOutputFps.toDouble())
                    .roundToLong()
                    .coerceIn(16L, 50L)
                // Target ~200 ms total transition (intermediate frames + 1 preserved terminal frame)
                val targetTotalTransitionFrames = (200.0 / transitionFrameMs.toDouble()).roundToInt().coerceIn(3, 12)
                val repairCount = (targetTotalTransitionFrames - 1).coerceIn(2, 11)
                val repairMids = InterpolationScheduler.interpolateBetween(
                    interpolator = interpolator,
                    frame0 = lastFrame.bitmap,
                    frame1 = firstFrame.bitmap,
                    intermediateCount = repairCount
                )
                val repaired = ArrayList<TimedBitmapFrame>(current.size + repairMids.size + 1)
                repaired.addAll(current)
                for (mid in repairMids) {
                    repaired.add(TimedBitmapFrame(mid, transitionFrameMs, isInterpolated = true))
                    generatedCount++
                }
                // Mandatory exact endpoint enforcement: append the exact preserved first frame
                repaired.add(
                    TimedBitmapFrame(
                        bitmap = firstFrame.bitmap.copy(Bitmap.Config.ARGB_8888, false),
                        durationMs = transitionFrameMs,
                        isInterpolated = false
                    )
                )
                current = repaired
                onProgress(1f)
            }

            return LoopRepairResult(
                frames = current,
                generatedCount = generatedCount,
                transitionMad = transitionMad,
                hasArtifactWarning = hasArtifactWarning
            )
        } catch (e: CancellationException) {
            throw e
        } finally {
            interpolator.close()
        }
    }

    /**
     * Verifies 100% pixel-for-pixel equality between the decoded first and final frames.
     */
    fun verifyDecodedEndpointEquality(firstDecoded: Bitmap, lastDecoded: Bitmap): Boolean {
        if (firstDecoded.width != lastDecoded.width || firstDecoded.height != lastDecoded.height) {
            return false
        }
        val w = firstDecoded.width
        val h = firstDecoded.height
        val p1 = IntArray(w * h)
        val p2 = IntArray(w * h)
        firstDecoded.getPixels(p1, 0, w, 0, 0, w, h)
        lastDecoded.getPixels(p2, 0, w, 0, 0, w, h)
        return p1.contentEquals(p2)
    }

    private fun resolveIntermediateCount(settings: GifConversionSettings, sourceFps: Float): Int {
        return when (settings.smoothMotionMode) {
            SmoothMotionMode.OFF -> 0
            SmoothMotionMode.X2 -> 1
            SmoothMotionMode.X3 -> 2
            SmoothMotionMode.X4 -> 3
            SmoothMotionMode.CUSTOM -> {
                val baseFps = sourceFps.coerceAtLeast(1f)
                val ratio = (settings.smoothMotionCustomFps / baseFps).roundToInt().coerceIn(1, 4)
                (ratio - 1).coerceAtLeast(0)
            }
        }
    }
}

internal class InMemoryTimedFrameSource(
    private val baseMetadata: VideoMetadata,
    private val frames: List<TimedBitmapFrame>
) : VideoFrameSource {
    override val metadata: VideoMetadata = baseMetadata
    override fun getFrameAtTimeUs(timeUs: Long, maxEdgePx: Int?): Bitmap? {
        if (frames.isEmpty()) return null
        var accUs = 0L
        for (f in frames) {
            accUs += f.durationMs.coerceAtLeast(10L) * 1000L
            if (timeUs < accUs) {
                return f.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
        }
        return frames.last().bitmap.copy(Bitmap.Config.ARGB_8888, false)
    }
    override fun close() {
        // Bitmaps are managed by caller/cache
    }
}
