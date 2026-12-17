package com.example

import android.graphics.Bitmap
import android.graphics.Color
import com.example.engine.FramePostprocessor
import com.example.engine.FramePreprocessor
import com.example.engine.GifConversionSettings
import com.example.engine.InterpolationScheduler
import com.example.engine.MediaCompressionSettings
import com.example.engine.Rife49OnnxInterpolator
import com.example.engine.SmoothMotionMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class FrameInterpolationEngineTest {

    private val modelFile = File(
        "C:\\Users\\mis\\.gemini\\antigravity\\brain\\36cfbfb9-d9c0-4c02-860a-9c04b83857c3\\scratch\\rife\\rife49.onnx"
    )

    @Test
    fun `preprocessor pads non-multiple-of-32 dimensions and postprocessor crops back`() {
        val src = Bitmap.createBitmap(50, 45, Bitmap.Config.ARGB_8888)
        src.eraseColor(Color.rgb(120, 200, 60))

        val (planar, padW, padH) = FramePreprocessor.bitmapToPlanarRgb(src)
        assertEquals(64, padW)
        assertEquals(64, padH)
        assertEquals(3 * 64 * 64, planar.size)

        val restored = FramePostprocessor.planarRgbToBitmap(planar, padW, padH, 50, 45)
        assertEquals(50, restored.width)
        assertEquals(45, restored.height)
        val pixel = restored.getPixel(25, 22)
        assertEquals(120, Color.red(pixel))
        assertEquals(200, Color.green(pixel))
        assertEquals(60, Color.blue(pixel))
    }

    @Test
    fun `interpolation scheduler skips inference on duplicate frames and scene cuts`() = runBlocking {
        assumeTrue("Downloaded rife49.onnx not found", modelFile.exists())
        Rife49OnnxInterpolator(modelFile).use { interpolator ->
            val black = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.BLACK)
            }
            val white = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
            }

            // Duplicate frames -> 0 inference calls
            val dupResult = InterpolationScheduler.interpolateBetween(interpolator, black, black, 2)
            assertEquals(2, dupResult.size)
            assertEquals(0, interpolator.performanceMonitor.interpolatedFramesCount)

            // Scene cut (black -> white, MAD = 1.0 >= 0.28) -> 0 inference calls
            val cutResult = InterpolationScheduler.interpolateBetween(interpolator, black, white, 2)
            assertEquals(2, cutResult.size)
            assertEquals(0, interpolator.performanceMonitor.interpolatedFramesCount)
        }
    }

    @Test
    fun `interpolation scheduler generates intermediate frame for smooth motion`() = runBlocking {
        assumeTrue("Downloaded rife49.onnx not found", modelFile.exists())
        Rife49OnnxInterpolator(modelFile).use { interpolator ->
            val f0 = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(40, 40, 40))
                for (y in 10 until 54) {
                    for (x in 10 until 22) {
                        setPixel(x, y, Color.rgb(220, 120, 60))
                    }
                }
            }
            val f1 = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(40, 40, 40))
                for (y in 10 until 54) {
                    for (x in 20 until 32) {
                        setPixel(x, y, Color.rgb(220, 120, 60))
                    }
                }
            }

            val mids = InterpolationScheduler.interpolateBetween(interpolator, f0, f1, 1)
            assertEquals(1, mids.size)
            assertEquals(1, interpolator.performanceMonitor.interpolatedFramesCount)
            assertEquals(64, mids[0].width)
            assertEquals(64, mids[0].height)
            assertTrue(InterpolationScheduler.computeMeanAbsoluteDifference(f0, mids[0]) > 0.005f)
        }
    }

    @Test
    fun `settings sanitize smooth motion and loop repair bounds`() {
        val gifSettings = GifConversionSettings(
            aiSmoothMotionEnabled = true,
            smoothMotionMode = SmoothMotionMode.CUSTOM,
            smoothMotionCustomFps = 999f,
            aiLoopRepairEnabled = true,
            aiLoopRepairFrameCount = 50
        ).sanitized()
        assertEquals(120f, gifSettings.smoothMotionCustomFps, 0.01f)
        assertEquals(16, gifSettings.aiLoopRepairFrameCount)

        val compSettings = MediaCompressionSettings(
            aiSmoothMotionEnabled = true,
            smoothMotionMode = SmoothMotionMode.X2,
            smoothMotionCustomFps = 5f
        ).sanitized()
        assertEquals(15f, compSettings.smoothMotionCustomFps, 0.01f)
    }

    @Test
    fun `repaired loop preview cache shares sequence and invalidates on settings change`() {
        val settingsA = GifConversionSettings(trimStartMs = 0L, trimEndMs = 1000L, aiLoopRepairEnabled = true)
        val settingsB = GifConversionSettings(trimStartMs = 0L, trimEndMs = 1500L, aiLoopRepairEnabled = true)
        val keyA = com.example.engine.RepairedLoopPreviewCache.buildKey("video.webm", settingsA)
        val keyB = com.example.engine.RepairedLoopPreviewCache.buildKey("video.webm", settingsB)

        val dummyBitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val result = com.example.engine.LoopRepairResult(
            frames = listOf(com.example.engine.TimedBitmapFrame(dummyBitmap, 40L, isInterpolated = true)),
            generatedCount = 1,
            transitionMad = 0.05f,
            hasArtifactWarning = false
        )

        com.example.engine.RepairedLoopPreviewCache.put(keyA, result)
        assertEquals(result, com.example.engine.RepairedLoopPreviewCache.get(keyA))
        assertEquals(null, com.example.engine.RepairedLoopPreviewCache.get(keyB))

        com.example.engine.RepairedLoopPreviewCache.clear()
        assertEquals(null, com.example.engine.RepairedLoopPreviewCache.get(keyA))
    }

    @Test
    fun `verifyDecodedEndpointEquality enforces 100 percent pixel identity`() {
        val f0 = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(10, 20, 30))
        }
        val fSame = f0.copy(Bitmap.Config.ARGB_8888, false)
        val fDiff = f0.copy(Bitmap.Config.ARGB_8888, true).apply {
            setPixel(0, 0, Color.rgb(11, 20, 30))
        }

        assertTrue(com.example.engine.AnimatedFrameSequenceProcessor.verifyDecodedEndpointEquality(f0, fSame))
        assertTrue(!com.example.engine.AnimatedFrameSequenceProcessor.verifyDecodedEndpointEquality(f0, fDiff))

        val passed = com.example.engine.LoopRepairVerificationResult(
            aiTransitionVerified = true,
            endpointsPixelIdentical = true
        )
        assertTrue(passed.exportVerificationPassed)

        val failedNoAi = com.example.engine.LoopRepairVerificationResult(
            aiTransitionVerified = false,
            endpointsPixelIdentical = true
        )
        assertTrue(!failedNoAi.exportVerificationPassed)
    }

    @Test
    fun `model manager verifies sha256 and deletes corrupted or unwanted models`() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val manager = com.example.engine.InterpolationModelManager(context)
        manager.deleteModel()
        assertTrue(!manager.isModelReady())
        assertEquals(0L, manager.getStorageUsageBytes())

        // Write a corrupted file -> verifySha256 must fail
        manager.modelFile.parentFile?.mkdirs()
        manager.modelFile.writeBytes(byteArrayOf(1, 2, 3, 4))
        assertTrue(!manager.verifySha256(manager.modelFile, com.example.engine.InterpolationModelManager.MODEL_SHA256))
        assertTrue(manager.deleteModel())
        assertEquals(0L, manager.getStorageUsageBytes())
    }
}
