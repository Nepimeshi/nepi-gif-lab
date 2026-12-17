package com.example

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.engine.AnimatedFrameSequenceProcessor
import com.example.engine.AnimatedWebPFrameSource
import com.example.engine.GifConversionSettings
import com.example.engine.InterpolationExecutionProvider
import com.example.engine.InterpolationModelManager
import com.example.engine.MediaInputType
import com.example.engine.OutputFormat
import com.example.engine.ResolutionPreset
import com.example.engine.Rife49OnnxInterpolator
import com.example.engine.VideoFrameSource
import com.example.engine.VideoMetadata
import com.example.engine.WebPConversionEngine
import com.example.engine.WebPQualityPreset
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Android instrumentation test verifying native Animated WebP AI Loop Repair export/decode
 * (~200ms transition at 24/30/60 FPS, 100% pixel-identical endpoints) and XNNPACK/NNAPI benchmarks.
 */
@RunWith(AndroidJUnit4::class)
class WebpAndRifeBenchmarkAndroidTest {

    @Test
    fun webp_ai_loop_repair_exports_decodes_and_verifies_endpoints_at_24_30_60_fps() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelManager = InterpolationModelManager(context)
        assumeTrue("RIFE 4.9 model not present on device", modelManager.isModelReady())

        val sourceCount = 4
        val w = 64
        val h = 64
        val frames = List(sourceCount) { idx ->
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(24, 28, 36))
                val startX = 8 + idx * 10
                for (y in 16 until 48) {
                    for (x in startX until (startX + 14).coerceAtMost(w)) {
                        setPixel(x, y, Color.rgb(240, 140, 40))
                    }
                }
            }
        }

        for (targetFps in listOf(24f, 30f, 60f)) {
            val source = object : VideoFrameSource {
                override val metadata = VideoMetadata(
                    uri = Uri.parse("content://test/webp_bar.mp4"),
                    displayName = "webp_bar.mp4",
                    durationMs = sourceCount * 100L,
                    rawWidth = w,
                    rawHeight = h,
                    metadataRotation = 0,
                    fileSizeBytes = 1024L,
                    frameRate = targetFps,
                    inputType = MediaInputType.VIDEO
                )
                override fun getFrameAtTimeUs(timeUs: Long, maxEdgePx: Int?): Bitmap {
                    val idx = ((timeUs / 100_000L).toInt()).coerceIn(0, frames.lastIndex)
                    return frames[idx].copy(Bitmap.Config.ARGB_8888, false)
                }
                override fun close() {}
            }

            val outFile = File(context.cacheDir, "ai_webp_${targetFps.toInt()}.webp").apply { delete() }
            val settings = GifConversionSettings(
                outputFormat = OutputFormat.WEBP,
                webpQualityPreset = WebPQualityPreset.LOSSLESS,
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = false,
                fps = targetFps,
                trimStartMs = 0L,
                trimEndMs = sourceCount * 100L,
                aiLoopRepairEnabled = true
            )

            WebPConversionEngine.encodeToFile(
                context = context,
                frameSource = source,
                settings = settings,
                outputFile = outFile
            )
            assertTrue("WebP file should exist", outFile.exists() && outFile.length() > 0L)

            AnimatedWebPFrameSource.open(context, Uri.fromFile(outFile)).use { decoded ->
                val transitionSumMs = decoded.metadata.frameDelaysMs.drop(sourceCount).sumOf { it.toLong() }
                assertTrue(
                    "WebP transition at ${targetFps}fps should be ~200ms (140..260ms), got ${transitionSumMs}ms",
                    transitionSumMs in 140L..260L
                )
                val first = decoded.getFrameAtTimeUs(0L)!!
                val last = decoded.getFrameAtTimeUs((decoded.metadata.durationMs - 1L).coerceAtLeast(0L) * 1000L)!!
                assertTrue(
                    "Decoded WebP endpoints must be 100% pixel-identical at ${targetFps}fps",
                    AnimatedFrameSequenceProcessor.verifyDecodedEndpointEquality(first, last)
                )
            }
        }
    }

    @Test
    fun benchmark_xnnpack_and_nnapi_on_device() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelManager = InterpolationModelManager(context)
        assumeTrue("RIFE 4.9 model not present on device", modelManager.isModelReady())

        val f0 = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.DKGRAY) }
        val f1 = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }

        for (provider in listOf(InterpolationExecutionProvider.XNNPACK, InterpolationExecutionProvider.NNAPI)) {
            Rife49OnnxInterpolator(modelManager.modelFile, provider = provider).use { interpolator ->
                val mid = interpolator.interpolate(f0, f1, 0.5f)
                assertTrue(mid.width == 128 && mid.height == 128)
                assertTrue(interpolator.performanceMonitor.interpolatedFramesCount == 1)
                mid.recycle()
            }
        }
    }
}
