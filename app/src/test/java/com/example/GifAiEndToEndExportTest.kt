package com.example

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.example.engine.AnimatedFrameSequenceProcessor
import com.example.engine.AnimatedGifFrameSource
import com.example.engine.DitherMode
import com.example.engine.GifConversionEngine
import com.example.engine.GifConversionSettings
import com.example.engine.InterpolationModelManager
import com.example.engine.MediaInputType
import com.example.engine.ResolutionPreset
import com.example.engine.SmoothMotionMode
import com.example.engine.VideoFrameSource
import com.example.engine.VideoMetadata
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

@RunWith(RobolectricTestRunner::class)
class GifAiEndToEndExportTest {

    private val scratchModelFile = File(
        "C:\\Users\\mis\\.gemini\\antigravity\\brain\\36cfbfb9-d9c0-4c02-860a-9c04b83857c3\\scratch\\rife\\rife49.onnx"
    )

    private fun ensureTestModelInstalled(): android.content.Context {
        assumeTrue("Downloaded rife49.onnx not found", scratchModelFile.exists())
        val context = RuntimeEnvironment.getApplication()
        val manager = InterpolationModelManager(context)
        if (!manager.isModelReady()) {
            manager.modelFile.parentFile?.mkdirs()
            scratchModelFile.copyTo(manager.modelFile, overwrite = true)
        }
        return context
    }

    private fun createMovingBarSource(frameCount: Int = 4): VideoFrameSource {
        val w = 64
        val h = 64
        val fps = 10f
        val durationMs = frameCount * 100L
        val frames = List(frameCount) { idx ->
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
        val meta = VideoMetadata(
            uri = Uri.parse("content://test/moving_bar.mp4"),
            displayName = "moving_bar.mp4",
            durationMs = durationMs,
            rawWidth = w,
            rawHeight = h,
            metadataRotation = 0,
            fileSizeBytes = 1024L,
            frameRate = fps,
            inputType = MediaInputType.VIDEO
        )
        return object : VideoFrameSource {
            override val metadata: VideoMetadata = meta
            override fun getFrameAtTimeUs(timeUs: Long, maxEdgePx: Int?): Bitmap {
                val idx = ((timeUs / 100_000L).toInt()).coerceIn(0, frames.lastIndex)
                return frames[idx].copy(Bitmap.Config.ARGB_8888, false)
            }
            override fun close() {}
        }
    }

    @Test
    fun `gif export with AI Loop Repair decodes with RIFE frames and 100 percent identical endpoints`() = runBlocking {
        val context = ensureTestModelInstalled()
        val source = createMovingBarSource(frameCount = 4)
        val outFile = File(context.cacheDir, "ai_loop_repair_e2e.gif").apply { delete() }

        val settings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = false,
            fps = 10f,
            ditherMode = DitherMode.NONE,
            trimStartMs = 0L,
            trimEndMs = 400L,
            aiLoopRepairEnabled = true
        )

        val stats = GifConversionEngine.encodeToFile(
            frameSource = source,
            settings = settings,
            outputFile = outFile,
            context = context
        )
        assertTrue("Exported GIF should exist and be non-empty", outFile.exists() && outFile.length() > 0L)
        assertTrue("Expected > 4 frames after AI Loop Repair, got ${stats.frameCount}", stats.frameCount > 4)
        // Total clip was 400ms + ~200ms AI loop repair transition -> <= 680ms
        assertTrue("Expected total duration <= 680ms (no 1s slow-motion), got ${stats.durationMs}ms", stats.durationMs <= 680L)

        AnimatedGifFrameSource.open(context, Uri.fromFile(outFile)).use { decoded ->
            assertTrue("Decoded GIF frameCount should be > 4", decoded.frameCount > 4)
            val firstDecoded = decoded.getFrameAtTimeUs(0L)
            val lastDecoded = decoded.getFrameAtTimeUs((decoded.metadata.durationMs - 1L).coerceAtLeast(0L) * 1000L)
            assertNotNull(firstDecoded)
            assertNotNull(lastDecoded)
            assertTrue(
                "Decoded first and final GIF frames must be 100% pixel-identical",
                AnimatedFrameSequenceProcessor.verifyDecodedEndpointEquality(firstDecoded!!, lastDecoded!!)
            )
        }
    }

    @Test
    fun `gif export with AI Smooth Motion 2x increases exported frame count`() = runBlocking {
        val context = ensureTestModelInstalled()
        val source = createMovingBarSource(frameCount = 4)
        val outFile = File(context.cacheDir, "ai_smooth_motion_e2e.gif").apply { delete() }

        val settings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = false,
            fps = 10f,
            trimStartMs = 0L,
            trimEndMs = 400L,
            aiSmoothMotionEnabled = true,
            smoothMotionMode = SmoothMotionMode.X2
        )

        val stats = GifConversionEngine.encodeToFile(
            frameSource = source,
            settings = settings,
            outputFile = outFile,
            context = context
        )
        assertTrue("Exported GIF should exist and be non-empty", outFile.exists() && outFile.length() > 0L)
        assertTrue("Expected > 4 frames for 2x AI Smooth Motion, got ${stats.frameCount}", stats.frameCount > 4)

        AnimatedGifFrameSource.open(context, Uri.fromFile(outFile)).use { decoded ->
            assertTrue("Decoded GIF frameCount should be > 4", decoded.frameCount > 4)
        }
    }

    @Test
    fun `ai loop repair transition duration is approx 200ms at 24 and 30 fps in decoded gif`() = runBlocking {
        val context = ensureTestModelInstalled()
        for (targetFps in listOf(24f, 30f)) {
            val sourceCount = 5
            val source = createMovingBarSource(frameCount = sourceCount)
            val outFile = File(context.cacheDir, "ai_loop_fps_${targetFps.toInt()}.gif").apply { delete() }
            val settings = GifConversionSettings(
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = false,
                fps = targetFps,
                ditherMode = DitherMode.NONE,
                trimStartMs = 0L,
                trimEndMs = sourceCount * 100L,
                aiLoopRepairEnabled = true
            )
            GifConversionEngine.encodeToFile(
                frameSource = source,
                settings = settings,
                outputFile = outFile,
                context = context
            )
            AnimatedGifFrameSource.open(context, Uri.fromFile(outFile)).use { decoded ->
                val transitionFrames = decoded.frameCount - sourceCount
                assertTrue("Expected >= 3 transition frames at ${targetFps}fps, got $transitionFrames", transitionFrames >= 3)
                var transitionSumMs = 0L
                for (i in sourceCount until decoded.frameCount) {
                    val delayMs = decoded.metadata.frameDelaysMs[i].toLong()
                    assertTrue("No transition frame should pause > 60ms, got ${delayMs}ms at $i", delayMs <= 60L)
                    transitionSumMs += delayMs
                }
                assertTrue(
                    "Transition sum at ${targetFps}fps should be ~200ms (140..260ms), got ${transitionSumMs}ms",
                    transitionSumMs in 140L..260L
                )
                val first = decoded.getFrameAtTimeUs(0L)!!
                val last = decoded.getFrameAtTimeUs((decoded.metadata.durationMs - 1L).coerceAtLeast(0L) * 1000L)!!
                assertTrue(
                    "Decoded endpoints must remain 100% pixel-identical at ${targetFps}fps",
                    AnimatedFrameSequenceProcessor.verifyDecodedEndpointEquality(first, last)
                )
            }
        }
    }

    @Test
    fun `ai loop repair sequence targets approx 200ms at 24, 30, and 60 fps`() = runBlocking {
        val context = ensureTestModelInstalled()
        val f0 = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(20, 30, 40)) }
        val f1 = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(20, 30, 40))
            for (y in 16 until 48) for (x in 16 until 32) setPixel(x, y, Color.rgb(220, 120, 40))
        }
        val inputFrames = listOf(
            com.example.engine.TimedBitmapFrame(f0, 40L),
            com.example.engine.TimedBitmapFrame(f1, 40L)
        )
        for (fps in listOf(24f, 30f, 60f)) {
            val res = AnimatedFrameSequenceProcessor.applyAiEnhancements(
                context = context,
                frames = inputFrames,
                settings = GifConversionSettings(useOriginalFps = true, aiLoopRepairEnabled = true),
                sourceFps = fps
            )
            val transitionFrames = res.frames.drop(inputFrames.size)
            val transitionSumMs = transitionFrames.sumOf { it.durationMs }
            assertTrue(
                "Transition at ${fps}fps should be ~200ms (160..240ms), got ${transitionSumMs}ms",
                transitionSumMs in 160L..240L
            )
            assertTrue(
                AnimatedFrameSequenceProcessor.verifyDecodedEndpointEquality(res.frames.first().bitmap, res.frames.last().bitmap)
            )
        }
    }
}
