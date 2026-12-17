package com.example

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.engine.InterpolationExecutionProvider
import com.example.engine.InterpolationModelManager
import com.example.engine.InterpolationScheduler
import com.example.engine.Rife49OnnxInterpolator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android instrumentation test for RIFE 4.9 ONNX runtime verification.
 * Tests both XNNPACK and NNAPI execution providers on actual Android hardware.
 */
@RunWith(AndroidJUnit4::class)
class Rife49AndroidRuntimeTest {

    @Test
    fun rife49_xnnpack_generates_valid_intermediate_frame() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelManager = InterpolationModelManager(context)
        assumeTrue(
            "RIFE 4.9 model not present on device at ${modelManager.modelFile.absolutePath}",
            modelManager.isModelReady()
        )

        Rife49OnnxInterpolator(
            modelFile = modelManager.modelFile,
            provider = InterpolationExecutionProvider.XNNPACK
        ).use { interpolator ->
            val f0 = createTestFrame(128, 128, barStartX = 20)
            val f1 = createTestFrame(128, 128, barStartX = 44)

            val mid = interpolator.interpolate(f0, f1, 0.5f)
            assertEquals(128, mid.width)
            assertEquals(128, mid.height)
            assertTrue(
                "Interpolated frame should differ from f0",
                InterpolationScheduler.computeMeanAbsoluteDifference(f0, mid) > 0.005f
            )
            assertTrue(
                "Model load time should be recorded",
                interpolator.performanceMonitor.modelLoadTimeMs >= 0L
            )
            assertEquals(1, interpolator.performanceMonitor.interpolatedFramesCount)
        }
    }

    @Test
    fun rife49_nnapi_generates_valid_intermediate_frame() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val modelManager = InterpolationModelManager(context)
        assumeTrue(
            "RIFE 4.9 model not present on device at ${modelManager.modelFile.absolutePath}",
            modelManager.isModelReady()
        )

        Rife49OnnxInterpolator(
            modelFile = modelManager.modelFile,
            provider = InterpolationExecutionProvider.NNAPI
        ).use { interpolator ->
            val f0 = createTestFrame(128, 128, barStartX = 20)
            val f1 = createTestFrame(128, 128, barStartX = 44)

            val mid = interpolator.interpolate(f0, f1, 0.5f)
            assertEquals(128, mid.width)
            assertEquals(128, mid.height)
            assertEquals(1, interpolator.performanceMonitor.interpolatedFramesCount)
        }
    }

    private fun createTestFrame(width: Int, height: Int, barStartX: Int): Bitmap {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(30, 30, 30))
        for (y in 16 until height - 16) {
            for (x in barStartX until (barStartX + 24).coerceAtMost(width)) {
                bmp.setPixel(x, y, Color.rgb(230, 140, 50))
            }
        }
        return bmp
    }
}
