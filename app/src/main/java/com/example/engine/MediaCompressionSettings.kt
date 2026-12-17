package com.example.engine

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class CompressionMode(val label: String) {
    LOSSLESS("Lossless"),
    LOSSY("Lossy")
}

enum class PhotoLossyFormat(
    val label: String,
    val extension: String,
    val mimeType: String
) {
    WEBP("WebP", "webp", "image/webp"),
    JPEG("JPEG", "jpg", "image/jpeg")
}

enum class VideoCompressionCodec(
    val label: String,
    val mimeType: String,
    val bppEfficiencyFactor: Double
) {
    H265("H.265 (HEVC)", "video/hevc", 0.65),
    H264("H.264 (AVC)", "video/avc", 1.0)
}

enum class CompressionResolution(
    val label: String,
    val shortEdgePx: Int?
) {
    ORIGINAL("Original", null),
    P1080("1080p", 1080),
    P720("720p", 720),
    P480("480p", 480),
    P360("360p", 360),
    P240("240p", 240)
}

data class MediaCompressionSettings(
    val mode: CompressionMode = CompressionMode.LOSSLESS,
    val resolution: CompressionResolution = CompressionResolution.ORIGINAL,
    val useOriginalFps: Boolean = true,
    val targetFps: Float = 24f,
    val qualityPercent: Int = 80,
    val photoFormat: PhotoLossyFormat = PhotoLossyFormat.WEBP,
    val videoCodec: VideoCompressionCodec = VideoCompressionCodec.H265,
    val targetSizeBytes: Long? = null,
    val keepResolutionForTargetSize: Boolean = false,
    val aiSmoothMotionEnabled: Boolean = false,
    val smoothMotionMode: SmoothMotionMode = SmoothMotionMode.OFF,
    val smoothMotionCustomFps: Float = 60f
) {
    fun sanitized(): MediaCompressionSettings {
        val safeFps = targetFps.coerceIn(MIN_VIDEO_FPS, MAX_VIDEO_FPS)
        val safeQuality = qualityPercent.coerceIn(10, 100)
        val safeRes = if (resolution.shortEdgePx != null && resolution.shortEdgePx < MIN_SHORT_EDGE_PX) {
            CompressionResolution.P240
        } else {
            resolution
        }
        val cleanTarget = targetSizeBytes?.takeIf { it > 0L }
        return copy(
            targetFps = safeFps,
            qualityPercent = safeQuality,
            resolution = safeRes,
            targetSizeBytes = cleanTarget,
            keepResolutionForTargetSize = keepResolutionForTargetSize && cleanTarget != null,
            smoothMotionCustomFps = (if (smoothMotionCustomFps.isFinite()) smoothMotionCustomFps else 60f).coerceIn(15f, 120f)
        )
    }

    fun resolveDimensions(sourceWidth: Int, sourceHeight: Int): Pair<Int, Int> {
        val srcW = sourceWidth.coerceAtLeast(2)
        val srcH = sourceHeight.coerceAtLeast(2)
        if (mode == CompressionMode.LOSSLESS || resolution.shortEdgePx == null) {
            return makeEven(srcW) to makeEven(srcH)
        }
        val shortEdge = min(srcW, srcH)
        val targetShort = resolution.shortEdgePx.coerceAtLeast(MIN_SHORT_EDGE_PX)
        if (shortEdge <= targetShort) {
            return makeEven(srcW) to makeEven(srcH)
        }
        val scale = targetShort.toDouble() / shortEdge.toDouble()
        val outW = makeEven((srcW * scale).roundToInt().coerceAtLeast(MIN_SHORT_EDGE_PX))
        val outH = makeEven((srcH * scale).roundToInt().coerceAtLeast(MIN_SHORT_EDGE_PX))
        return outW to outH
    }

    fun resolveVideoFps(sourceFps: Float): Float {
        val safeSrc = sourceFps.takeIf { it > 0f } ?: 30f
        if (mode == CompressionMode.LOSSLESS || useOriginalFps) {
            return safeSrc
        }
        val floor = min(safeSrc, MIN_VIDEO_FPS).coerceAtLeast(1f)
        val ceil = max(floor, safeSrc)
        return targetFps.coerceIn(floor, ceil)
    }

    companion object {
        const val MIN_VIDEO_FPS = 14f
        const val MAX_VIDEO_FPS = 60f
        const val MIN_SHORT_EDGE_PX = 240

        private fun makeEven(value: Int): Int {
            val v = value.coerceAtLeast(2)
            return if (v % 2 == 0) v else v - 1
        }
    }
}

object MediaTargetSizeOptimizer {

    const val MIN_FPS = MediaCompressionSettings.MIN_VIDEO_FPS
    const val MIN_SHORT_EDGE_PX = MediaCompressionSettings.MIN_SHORT_EDGE_PX

    data class TargetSizeRecommendation(
        val settings: MediaCompressionSettings,
        val estimatedBytes: Long,
        val summary: String,
        val hitFloorLimit: Boolean
    )

    fun recommendForVideo(
        sourceWidth: Int,
        sourceHeight: Int,
        sourceFps: Float,
        durationMs: Long,
        targetBytes: Long,
        preferredPhotoFormat: PhotoLossyFormat = PhotoLossyFormat.WEBP,
        videoCodec: VideoCompressionCodec = VideoCompressionCodec.H265,
        strategy: TargetSizeStrategy = TargetSizeStrategy.AUTOMATIC
    ): TargetSizeRecommendation {
        val safeTarget = targetBytes.coerceAtLeast(16L * 1024L)
        val safeSrcW = sourceWidth.coerceAtLeast(2)
        val safeSrcH = sourceHeight.coerceAtLeast(2)
        val safeSrcFps = sourceFps.takeIf { it > 0f } ?: 30f
        val durationSec = (durationMs / 1000.0).coerceAtLeast(0.5)

        val totalBudgetBps = (safeTarget * 8.0) / durationSec
        val audioAllowanceBps = min(96_000.0, totalBudgetBps * 0.25)
        val videoBudgetBps = (totalBudgetBps - audioAllowanceBps).coerceAtLeast(40_000.0)

        val srcShort = min(safeSrcW, safeSrcH)
        val resCandidates = if (strategy == TargetSizeStrategy.KEEP_RESOLUTION) {
            listOf(CompressionResolution.ORIGINAL)
        } else {
            CompressionResolution.entries.filter { res ->
                res.shortEdgePx == null || (res.shortEdgePx >= MIN_SHORT_EDGE_PX && res.shortEdgePx < srcShort)
            }
        }

        val fpsCandidates = if (strategy == TargetSizeStrategy.LOCK_FRAMERATE) {
            listOf(safeSrcFps.coerceAtLeast(1f))
        } else {
            buildList {
                if (safeSrcFps >= MIN_FPS) add(safeSrcFps.coerceAtMost(30f))
                listOf(24f, 20f, 18f, 15f, MIN_FPS).forEach { candidate ->
                    if (candidate <= max(MIN_FPS, safeSrcFps) + 0.05f) add(candidate)
                }
            }.map { it.coerceAtLeast(MIN_FPS) }.distinct().sortedDescending()
        }

        val cleanBppThreshold = 0.065 * videoCodec.bppEfficiencyFactor
        val floorBppThreshold = 0.045 * videoCodec.bppEfficiencyFactor

        var bestRes = resCandidates.lastOrNull() ?: CompressionResolution.ORIGINAL
        var bestFps = fpsCandidates.lastOrNull() ?: MIN_FPS
        var bestBpp = 0.0
        var foundClean = false

        // Above / at 720p: prioritize visual quality & resolution over FPS (can lower FPS down to 14 to hold >= 720p).
        val hdOrAbove = resCandidates.filter { res ->
            val edge = res.shortEdgePx ?: srcShort
            edge >= 720
        }
        // Below 720p: prioritize smoother FPS over further resolution drops.
        val below720 = resCandidates.filter { res ->
            val edge = res.shortEdgePx ?: srcShort
            edge < 720
        }

        outer@ for (res in hdOrAbove) {
            val probeSettings = MediaCompressionSettings(
                mode = CompressionMode.LOSSY,
                resolution = res
            )
            val (w, h) = probeSettings.resolveDimensions(safeSrcW, safeSrcH)
            for (fps in fpsCandidates) {
                val bpp = videoBudgetBps / (w.toDouble() * h.toDouble() * fps.toDouble())
                if (bpp >= cleanBppThreshold) {
                    bestRes = res
                    bestFps = fps
                    bestBpp = bpp
                    foundClean = true
                    break@outer
                }
            }
        }

        if (!foundClean && below720.isNotEmpty()) {
            outerBelow@ for (fps in fpsCandidates) {
                for (res in below720) {
                    val probeSettings = MediaCompressionSettings(
                        mode = CompressionMode.LOSSY,
                        resolution = res
                    )
                    val (w, h) = probeSettings.resolveDimensions(safeSrcW, safeSrcH)
                    val bpp = videoBudgetBps / (w.toDouble() * h.toDouble() * fps.toDouble())
                    if (bpp >= cleanBppThreshold) {
                        bestRes = res
                        bestFps = fps
                        bestBpp = bpp
                        foundClean = true
                        break@outerBelow
                    }
                }
            }
        }

        if (!foundClean) {
            bestRes = resCandidates.lastOrNull() ?: CompressionResolution.P240
            bestFps = fpsCandidates.lastOrNull() ?: MIN_FPS
            val (w, h) = MediaCompressionSettings(mode = CompressionMode.LOSSY, resolution = bestRes)
                .resolveDimensions(safeSrcW, safeSrcH)
            bestBpp = videoBudgetBps / (w.toDouble() * h.toDouble() * bestFps.toDouble())
        }

        val normalizedBpp = bestBpp / videoCodec.bppEfficiencyFactor
        val quality = ((normalizedBpp / 0.14) * 55.0 + 35.0).roundToInt().coerceIn(35, 92)
        val useOrigFps = strategy == TargetSizeStrategy.LOCK_FRAMERATE || bestFps >= safeSrcFps - 0.5f
        val recSettings = MediaCompressionSettings(
            mode = CompressionMode.LOSSY,
            resolution = bestRes,
            useOriginalFps = useOrigFps,
            targetFps = bestFps.coerceAtLeast(MIN_FPS),
            qualityPercent = quality,
            photoFormat = preferredPhotoFormat,
            videoCodec = videoCodec,
            targetSizeBytes = safeTarget,
            keepResolutionForTargetSize = strategy == TargetSizeStrategy.KEEP_RESOLUTION
        ).sanitized()

        val hitFloor = !foundClean && bestBpp < floorBppThreshold
        val estimatedOut = ((videoBudgetBps + audioAllowanceBps) * durationSec / 8.0).roundToLong()
        val fpsLabel = if (recSettings.useOriginalFps) "Original FPS" else "${recSettings.targetFps.roundToInt()} FPS"
        val summary = "${recSettings.resolution.label} · $fpsLabel · ${videoCodec.label} · ${recSettings.qualityPercent}% quality"

        return TargetSizeRecommendation(
            settings = recSettings,
            estimatedBytes = estimatedOut,
            summary = summary,
            hitFloorLimit = hitFloor
        )
    }

    fun recommendForPhoto(
        sourceWidth: Int,
        sourceHeight: Int,
        sourceSizeBytes: Long,
        targetBytes: Long,
        preferredFormat: PhotoLossyFormat = PhotoLossyFormat.WEBP,
        strategy: TargetSizeStrategy = TargetSizeStrategy.AUTOMATIC
    ): TargetSizeRecommendation {
        val safeTarget = targetBytes.coerceAtLeast(4L * 1024L)
        val safeSrcW = sourceWidth.coerceAtLeast(2)
        val safeSrcH = sourceHeight.coerceAtLeast(2)
        val srcShort = min(safeSrcW, safeSrcH)

        val resCandidates = if (strategy == TargetSizeStrategy.KEEP_RESOLUTION) {
            listOf(CompressionResolution.ORIGINAL)
        } else {
            CompressionResolution.entries.filter { res ->
                res.shortEdgePx == null || (res.shortEdgePx >= MIN_SHORT_EDGE_PX && res.shortEdgePx < srcShort)
            }
        }
        val qualityCandidates = listOf(90, 82, 74, 65, 55, 45, 35)
        val baseBpp = if (preferredFormat == PhotoLossyFormat.WEBP) 0.14 else 0.21

        var chosenRes = resCandidates.lastOrNull() ?: CompressionResolution.P240
        var chosenQuality = 35
        var estimated = safeTarget
        var found = false

        outer@ for (res in resCandidates) {
            val probe = MediaCompressionSettings(mode = CompressionMode.LOSSY, resolution = res)
            val (w, h) = probe.resolveDimensions(safeSrcW, safeSrcH)
            val pixels = w.toDouble() * h.toDouble()
            for (q in qualityCandidates) {
                val scaleFactor = (q / 80.0).pow(1.25)
                var estBytes = (pixels * baseBpp * scaleFactor).roundToLong().coerceAtLeast(1024L)
                if (sourceSizeBytes > 0L) {
                    estBytes = min(estBytes, sourceSizeBytes)
                }
                if (estBytes <= safeTarget) {
                    chosenRes = res
                    chosenQuality = q
                    estimated = estBytes
                    found = true
                    break@outer
                }
            }
        }

        if (!found) {
            val probe = MediaCompressionSettings(mode = CompressionMode.LOSSY, resolution = chosenRes)
            val (w, h) = probe.resolveDimensions(safeSrcW, safeSrcH)
            estimated = (w.toDouble() * h.toDouble() * baseBpp * (35.0 / 80.0).pow(1.25))
                .roundToLong()
                .coerceAtLeast(1024L)
        }

        val recSettings = MediaCompressionSettings(
            mode = CompressionMode.LOSSY,
            resolution = chosenRes,
            useOriginalFps = true,
            targetFps = 24f,
            qualityPercent = chosenQuality,
            photoFormat = preferredFormat,
            targetSizeBytes = safeTarget,
            keepResolutionForTargetSize = strategy == TargetSizeStrategy.KEEP_RESOLUTION
        ).sanitized()

        val summary = "${recSettings.resolution.label} · ${preferredFormat.label} · ${recSettings.qualityPercent}% quality"
        return TargetSizeRecommendation(
            settings = recSettings,
            estimatedBytes = estimated,
            summary = summary,
            hitFloorLimit = !found
        )
    }

    fun estimateVideoOutputBytes(
        sourceWidth: Int,
        sourceHeight: Int,
        sourceFps: Float,
        durationMs: Long,
        settings: MediaCompressionSettings,
        codecOverride: VideoCompressionCodec = settings.videoCodec,
        sourceSizeBytes: Long = 0L
    ): Long {
        val clean = settings.sanitized()
        if (clean.targetSizeBytes != null && clean.mode == CompressionMode.LOSSY) {
            return clean.targetSizeBytes
        }
        val effectiveQuality = if (clean.mode == CompressionMode.LOSSLESS) 90 else clean.qualityPercent
        val effectiveCodec = if (clean.mode == CompressionMode.LOSSLESS) VideoCompressionCodec.H265 else codecOverride
        val effSettings = if (clean.mode == CompressionMode.LOSSLESS) {
            clean.copy(
                mode = CompressionMode.LOSSY,
                resolution = CompressionResolution.ORIGINAL,
                useOriginalFps = true,
                qualityPercent = effectiveQuality
            )
        } else {
            clean
        }
        val (outW, outH) = effSettings.resolveDimensions(sourceWidth, sourceHeight)
        val targetFps = effSettings.resolveVideoFps(sourceFps)
        val durationSec = (durationMs.coerceAtLeast(250L) / 1000.0).coerceAtLeast(0.5)
        val qFactor = 0.05 + (effectiveQuality / 100.0) * 0.16
        val codecEfficiency = effectiveCodec.bppEfficiencyFactor
        val videoBps = (outW.toDouble() * outH.toDouble() * targetFps.toDouble() * qFactor * codecEfficiency)
            .coerceIn(100_000.0, 20_000_000.0)
        val audioBps = 96_000.0
        val rawEstimate = ((videoBps + audioBps) * durationSec / 8.0).roundToLong().coerceAtLeast(8L * 1024L)
        return if (clean.mode == CompressionMode.LOSSLESS && sourceSizeBytes > 0L) {
            min(rawEstimate, (sourceSizeBytes * 0.80).roundToLong().coerceAtLeast(8L * 1024L))
        } else {
            rawEstimate
        }
    }

    fun estimatePhotoOutputBytes(
        sourceWidth: Int,
        sourceHeight: Int,
        sourceSizeBytes: Long,
        settings: MediaCompressionSettings
    ): Long {
        val clean = settings.sanitized()
        if (clean.mode == CompressionMode.LOSSY && clean.targetSizeBytes != null) {
            return if (sourceSizeBytes > 0L) min(clean.targetSizeBytes, sourceSizeBytes) else clean.targetSizeBytes
        }
        if (clean.mode == CompressionMode.LOSSLESS) {
            return if (sourceSizeBytes > 0L) {
                (sourceSizeBytes * 0.68).roundToLong().coerceAtLeast(2L * 1024L)
            } else {
                (sourceWidth.coerceAtLeast(2).toLong() * sourceHeight.coerceAtLeast(2).toLong() / 4L)
                    .coerceAtLeast(4L * 1024L)
            }
        }
        val (w, h) = clean.resolveDimensions(sourceWidth, sourceHeight)
        val baseBpp = if (clean.photoFormat == PhotoLossyFormat.WEBP) 0.14 else 0.21
        val scaleFactor = (clean.qualityPercent / 80.0).pow(1.25)
        var est = (w.toDouble() * h.toDouble() * baseBpp * scaleFactor).roundToLong().coerceAtLeast(1024L)
        if (sourceSizeBytes > 0L) {
            est = min(est, (sourceSizeBytes * 0.95).roundToLong().coerceAtLeast(1024L))
        }
        return est
    }
}
