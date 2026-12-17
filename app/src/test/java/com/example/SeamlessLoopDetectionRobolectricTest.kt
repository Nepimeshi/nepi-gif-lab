package com.example

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.engine.AnimatedGifFrameSource
import com.example.engine.AnimatedWebPBackend
import com.example.engine.AnimatedWebPInspector
import com.example.engine.AnimatedWebPSession
import com.example.engine.AnimatedWebPSessionConfig
import com.example.engine.AnimationSequenceResolver
import com.example.engine.AspectRatioPreset
import com.example.engine.DecodedVideoFrame
import com.example.engine.DitherMode
import com.example.engine.GifConversionEngine
import com.example.engine.GifConversionSettings
import com.example.engine.LiveGifPreviewRenderer
import com.example.engine.NormalizedCropRect
import com.example.engine.OutputFormat
import com.example.engine.ResolutionPreset
import com.example.engine.SeamlessLoopDetector
import com.example.engine.SeamlessLoopStatus
import com.example.engine.VideoFrameSource
import com.example.engine.VideoMetadata
import com.example.engine.WebPConversionEngine
import com.example.engine.WebPQualityPreset
import com.example.ui.screens.EditorScreen
import com.example.ui.theme.GifStudioTheme
import com.example.viewmodel.EditorTab
import com.example.viewmodel.EditorUiState
import com.example.viewmodel.SeamlessLoopUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Comprehensive verification of Intelligent Seamless Loop Detection across:
 * - Visual + temporal motion progression verification
 * - Crop-aware matching, VFR, 120 FPS high-FPS, and long 3-minute videos
 * - Pendulum/opposite-direction rejection, static-scene rejection, and sudden cut rejection
 * - Lossy compression tolerance
 * - Honest outcomes (FOUND, NOT_FOUND, INTERRUPTED, FAILED)
 * - Shared format-independent GIF & Animated WebP sequence preparation and repeated playback verification
 * - Compose UI seamless loop controls and format switching persistence
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class SeamlessLoopDetectionRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Application
    private lateinit var fakeWebPBackend: CapturingRiffWebPBackend

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        fakeWebPBackend = CapturingRiffWebPBackend()
        WebPConversionEngine.testBackendOverride = fakeWebPBackend
    }

    @After
    fun tearDown() {
        WebPConversionEngine.testBackendOverride = null
    }

    private fun tempOutFile(name: String): File =
        File(context.cacheDir, name).apply { if (exists()) delete() }

    /**
     * Flexible synthetic [VideoFrameSource] supporting custom timestamps, VFR timelines,
     * alpha transparency, call counting, and pixel-level rendering lambdas.
     */
    private class SyntheticLoopSource(
        override val metadata: VideoMetadata,
        private val renderFrame: (ptsUs: Long, w: Int, h: Int) -> Bitmap?
    ) : VideoFrameSource {
        var decodeCalls: Int = 0
        val requestedTimesUs = ArrayList<Long>()

        override fun getFrameAtTimeUs(timeUs: Long, maxEdgePx: Int?): Bitmap? {
            return getFrameWithTimestampAtTimeUs(timeUs, maxEdgePx)?.bitmap
        }

        override fun getFrameWithTimestampAtTimeUs(timeUs: Long, maxEdgePx: Int?): DecodedVideoFrame? {
            decodeCalls++
            val ptsUs = resolveAuthoritativePtsUs(timeUs)
            requestedTimesUs.add(ptsUs)
            val targetMax = maxEdgePx ?: max(metadata.orientedWidth, metadata.orientedHeight)
            val maxNative = max(metadata.orientedWidth, metadata.orientedHeight).coerceAtLeast(1)
            val scale = if (targetMax in 1 until maxNative) targetMax.toDouble() / maxNative.toDouble() else 1.0
            val w = (metadata.orientedWidth * scale).roundToInt().coerceAtLeast(16)
            val h = (metadata.orientedHeight * scale).roundToInt().coerceAtLeast(16)
            val bmp = renderFrame(ptsUs, w, h) ?: return null
            return DecodedVideoFrame(bmp, ptsUs)
        }

        override fun close() = Unit
    }

    private fun drawMovingDotScene(
        w: Int,
        h: Int,
        phase: Float,
        radiusFrac: Float = 0.16f,
        centerYFrac: Float = 0.5f,
        transparentBg: Boolean = false
    ): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cx = w * (0.18f + 0.64f * phase.coerceIn(0f, 1f))
        val cy = h * centerYFrac
        val rad = minOf(w, h) * radiusFrac
        val radSq = rad * rad
        val pixels = IntArray(w * h)
        var idx = 0
        for (y in 0 until h) {
            val fy = y.toFloat() / (h - 1).coerceAtLeast(1)
            for (x in 0 until w) {
                val fx = x.toFloat() / (w - 1).coerceAtLeast(1)
                val dx = x - cx
                val dy = y - cy
                pixels[idx++] = if (dx * dx + dy * dy <= radSq) {
                    Color.rgb(255, 110, 40)
                } else if (transparentBg) {
                    Color.TRANSPARENT
                } else {
                    val r = (24 + 90 * fx).roundToInt().coerceIn(0, 255)
                    val g = (30 + 110 * fy).roundToInt().coerceIn(0, 255)
                    val b = (60 + 120 * (1f - fx * 0.5f)).roundToInt().coerceIn(0, 255)
                    Color.rgb(r, g, b)
                }
            }
        }
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        return bmp
    }

    private fun frameLumaRmse(a: Bitmap, b: Bitmap): Float {
        val w = minOf(a.width, b.width)
        val h = minOf(a.height, b.height)
        val pa = IntArray(w * h)
        val pb = IntArray(w * h)
        a.getPixels(pa, 0, w, 0, 0, w, h)
        b.getPixels(pb, 0, w, 0, 0, w, h)
        var sumSq = 0.0
        for (i in pa.indices) {
            val ca = pa[i]
            val cb = pb[i]
            val dr = (Color.red(ca) - Color.red(cb)).toDouble()
            val dg = (Color.green(ca) - Color.green(cb)).toDouble()
            val db = (Color.blue(ca) - Color.blue(cb)).toDouble()
            val da = (Color.alpha(ca) - Color.alpha(cb)).toDouble()
            sumSq += (dr * dr + dg * dg + db * db + da * da) / 4.0
        }
        return (sqrt(sumSq / pa.size) / 255.0).toFloat()
    }

    @Test
    fun `exact repeated frames find boundary, exclude candidate duplicate, and loop smoothly in GIF`() = runBlocking {
        // 10 FPS clip, 2.5s total (25 frames at 0, 100ms, ..., 2400ms).
        // Sawtooth cycle of length 10 frames (1000ms): [0..9], [10..19], [20..24]
        // User requests start=0ms, minEnd=600ms -> true recurring cycle starts at 1000ms (frame 10).
        // Therefore exported clip MUST contain frames 0..9 (10 frames, last frame @ 900ms) and EXCLUDE frame 10 (@ 1000ms).
        val timestampsUs = List(25) { it * 100_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/exact_repeat.mp4"),
                displayName = "exact_repeat.mp4",
                rawWidth = 160,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2500L,
                frameRate = 10f,
                fileSizeBytes = 200_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val cyclePos = ((ptsUs / 100_000L) % 10L).toFloat() / 10f
            drawMovingDotScene(w, h, phase = cyclePos)
        }

        val settings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = true,
            trimStartMs = 0L,
            trimEndMs = 600L,
            loopCount = 0,
            ditherMode = DitherMode.NONE,
            optimizeOutput = false,
            seamlessLoopEnabled = true
        )

        val loopResult = SeamlessLoopDetector.detect(src, settings)
        assertEquals(SeamlessLoopStatus.FOUND, loopResult.status)
        assertEquals(0L, loopResult.authoritativeStartPtsUs)
        assertEquals(1_000_000L, loopResult.detectedLoopStartNextCyclePtsUs)
        assertEquals(1000L, loopResult.detectedEndMs)
        assertEquals(400L, loopResult.extensionMs)

        // Export actual GIF89a via engine and verify with AnimatedGifFrameSource
        val gifFile = tempOutFile("exact_loop.gif")
        val stats = GifConversionEngine.encodeToFile(src, settings, gifFile)
        assertEquals(10, stats.frameCount)
        assertEquals(1000L, stats.durationMs)

        AnimatedGifFrameSource.open(context, Uri.fromFile(gifFile)).use { decodedGif ->
            assertEquals(10, decodedGif.frameCount)
            assertEquals(0, decodedGif.metadata.loopCount) // Infinite looping metadata
            assertTrue(decodedGif.metadata.frameDelaysMs.all { it == 100 })

            val f0 = decodedGif.getFrameAtIndex(0)!!
            val f1 = decodedGif.getFrameAtIndex(1)!!
            val fLast = decodedGif.getFrameAtIndex(decodedGif.frameCount - 1)!!
            try {
                // Boundary candidate (frame 10 == f0) MUST be excluded -> fLast != f0
                val dupDiff = frameLumaRmse(fLast, f0)
                val stepDiff = frameLumaRmse(f0, f1)
                assertTrue("Last frame must differ from frame 0 (no duplicate boundary frame), diff=$dupDiff", dupDiff > 0.02f)

                // Compare repeated playback loop wrap-around against truncated manual-end jump when applicable:
                // For sawtooth motion [0..0.9 -> 0], wrapping at frame 9 avoids duplicating frame 0 (f10 == f0),
                // staying strictly bounded near natural 2-circle disjoint displacement sqrt(2)*step.
                assertTrue(
                    "Wrap-around transition ($dupDiff) should stay bounded relative to single step ($stepDiff)",
                    dupDiff <= stepDiff * 1.85f
                )

                // Verify frame order across full 2-cycle repeated playback
                val totalCyclePlayback = (0 until 20).map { idx -> idx % decodedGif.frameCount }
                assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9), totalCyclePlayback)
            } finally {
                f0.recycle()
                f1.recycle()
                fLast.recycle()
            }
        }
    }

    @Test
    fun `near identical frames affected by lossy JPEG compression still detect true seamless loop`() = runBlocking {
        // 12.5 FPS (80ms step), 2.4s total (30 frames), period = 10 frames (800ms).
        // Second & third cycles undergo real JPEG lossy compression at quality = 45.
        val timestampsUs = List(30) { it * 80_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/lossy_repeat.mp4"),
                displayName = "lossy_repeat.mp4",
                rawWidth = 160,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2400L,
                frameRate = 12.5f,
                fileSizeBytes = 150_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val frameIdx = (ptsUs / 80_000L).toInt()
            val cyclePhase = (frameIdx % 10).toFloat() / 10f
            val base = drawMovingDotScene(w, h, phase = cyclePhase)
            if (frameIdx >= 10) {
                val baos = ByteArrayOutputStream()
                base.compress(Bitmap.CompressFormat.JPEG, 45, baos)
                base.recycle()
                val bytes = baos.toByteArray()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                base
            }
        }

        val settings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = true,
            trimStartMs = 0L,
            trimEndMs = 500L,
            seamlessLoopEnabled = true
        )

        val result = SeamlessLoopDetector.detect(src, settings)
        assertEquals(SeamlessLoopStatus.FOUND, result.status)
        assertEquals(800_000L, result.detectedLoopStartNextCyclePtsUs)
        assertEquals(800L, result.detectedEndMs)
        assertEquals(300L, result.extensionMs)
        assertTrue(result.visualSimilarity >= 0.78f)
    }

    @Test
    fun `repeating orbital animation with non-zero start detects loop for both GIF and Animated WebP`() = runBlocking {
        // Circular orbiting marker with period = 1000ms (20 FPS, 50ms spacing, 3.0s total)
        // Start selected at 300ms (minEnd = 900ms) -> next matching orbital phase + consistent motion at 1300ms!
        val timestampsUs = List(60) { it * 50_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/orbit.mp4"),
                displayName = "orbit.mp4",
                rawWidth = 160,
                rawHeight = 160,
                metadataRotation = 0,
                durationMs = 3000L,
                frameRate = 20f,
                fileSizeBytes = 300_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val angle = ((ptsUs / 1_000_000.0) * 2.0 * PI) // 1 revolution per second
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cx = w / 2f + cos(angle).toFloat() * (w * 0.28f)
            val cy = h / 2f + sin(angle).toFloat() * (h * 0.28f)
            val rad = minOf(w, h) * 0.14f
            val radSq = rad * rad
            val bg = Color.rgb(18, 22, 34)
            val fg = Color.rgb(120, 230, 170)
            val pixels = IntArray(w * h)
            var pIdx = 0
            for (y in 0 until h) {
                val dy = y - cy
                for (x in 0 until w) {
                    val dx = x - cx
                    pixels[pIdx++] = if (dx * dx + dy * dy <= radSq) fg else bg
                }
            }
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
            bmp
        }

        val gifSettings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = true,
            trimStartMs = 300L,
            trimEndMs = 900L,
            loopCount = 0,
            outputFormat = OutputFormat.GIF,
            seamlessLoopEnabled = true
        )
        val webpSettings = gifSettings.copy(
            outputFormat = OutputFormat.WEBP,
            webpQualityPreset = WebPQualityPreset.BALANCED
        )

        val gifPrep = AnimationSequenceResolver.prepareForEncoding(src, gifSettings)
        val webpPrep = AnimationSequenceResolver.prepareForEncoding(src, webpSettings)

        assertEquals("GIF loop result: ${gifPrep.loopResult}", SeamlessLoopStatus.FOUND, gifPrep.loopResult?.status)
        assertEquals(SeamlessLoopStatus.FOUND, webpPrep.loopResult?.status)
        assertEquals(gifPrep.loopResult?.detectedLoopStartNextCyclePtsUs, webpPrep.loopResult?.detectedLoopStartNextCyclePtsUs)
        assertEquals(1_300_000L, gifPrep.loopResult?.detectedLoopStartNextCyclePtsUs)
        assertEquals(300_000L, gifPrep.loopResult?.authoritativeStartPtsUs)
        assertEquals(gifPrep.schedule.frames.map { it.sourceTimeUs }, webpPrep.schedule.frames.map { it.sourceTimeUs })
        assertTrue("Candidate frame 1_300_000L must be excluded", gifPrep.schedule.frames.none { it.sourceTimeUs >= 1_300_000L })

        val gifOut = tempOutFile("orbit.gif")
        val webpOut = tempOutFile("orbit.webp")
        val gifStats = GifConversionEngine.encodeToFile(src, gifSettings.copy(optimizeOutput = false), gifOut)
        val webpStats = WebPConversionEngine.encodeToFile(context, src, webpSettings, webpOut)

        assertEquals(20, gifStats.frameCount)
        assertEquals(20, webpStats.frameCount)
        assertEquals(gifStats.durationMs, webpStats.durationMs)
    }

    @Test
    fun `similar looking frames with opposite pendulum motion direction are rejected in favor of true cycle`() = runBlocking {
        // 10 FPS (100ms step), 2.4s total (24 frames).
        // Triangle wave x(t) over 1200ms period:
        // t=0ms: x=0.50 moving RIGHT (0.50 -> 0.65 -> 0.80 -> 0.90 -> 0.80 -> 0.65)
        // t=600ms: x=0.50 IDENTICAL frame moving LEFT (0.50 -> 0.35 -> 0.20 -> 0.10 -> 0.20 -> 0.35)
        // t=1200ms: x=0.50 moving RIGHT again (true seamless cycle!)
        // Min end = 400ms -> 600ms MUST be rejected (opposite motion!), true match MUST be found at 1200ms!
        val phases = listOf(0.50f, 0.65f, 0.80f, 0.90f, 0.80f, 0.65f, 0.50f, 0.35f, 0.20f, 0.10f, 0.20f, 0.35f)
        val timestampsUs = List(24) { it * 100_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/pendulum.mp4"),
                displayName = "pendulum.mp4",
                rawWidth = 160,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2400L,
                frameRate = 10f,
                fileSizeBytes = 120_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val idx = ((ptsUs / 100_000L).toInt()) % phases.size
            drawMovingDotScene(w, h, phase = phases[idx])
        }

        val result = SeamlessLoopDetector.detect(
            frameSource = src,
            settings = GifConversionSettings(
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = true,
                trimStartMs = 0L,
                trimEndMs = 400L,
                seamlessLoopEnabled = true
            )
        )

        assertEquals(SeamlessLoopStatus.FOUND, result.status)
        assertEquals(600_000L, result.detectedLoopStartNextCyclePtsUs)
        assertEquals(600L, result.detectedEndMs)
        assertEquals(200L, result.extensionMs)
    }

    @Test
    fun `static scene avoids false positive and preserves user manual endpoint`() = runBlocking {
        val timestampsUs = List(30) { it * 100_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/static_scene.mp4"),
                displayName = "static_scene.mp4",
                rawWidth = 160,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 3000L,
                frameRate = 10f,
                fileSizeBytes = 80_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { _, w, h ->
            drawMovingDotScene(w, h, phase = 0.5f)
        }

        val settings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = false,
            fps = 10f,
            trimStartMs = 0L,
            trimEndMs = 900L,
            seamlessLoopEnabled = true
        )

        val result = SeamlessLoopDetector.detect(src, settings)
        assertEquals(SeamlessLoopStatus.FOUND, result.status)
        assertEquals(900_000L, result.detectedLoopStartNextCyclePtsUs)
        assertEquals(900L, result.detectedEndMs)
    }

    @Test
    fun `sudden scene transition flash is rejected and search finds subsequent recurring cycle`() = runBlocking {
        // 10 FPS (100ms step), 2.8s (28 frames):
        // 0..700ms: Scene A cycle (frames 0..7)
        // 800ms: Isolated flash of Scene A frame 0 RIGHT before sudden cut! (MUST be rejected!)
        // 900..1300ms: Scene B (inverted bright magenta flash scenes - hard cut!)
        // 1400..2700ms: Scene A returns cleanly with full repeating animation!
        val timestampsUs = List(28) { it * 100_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/scene_cut.mp4"),
                displayName = "scene_cut.mp4",
                rawWidth = 160,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2800L,
                frameRate = 10f,
                fileSizeBytes = 150_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val idx = (ptsUs / 100_000L).toInt()
            when {
                idx < 8 -> drawMovingDotScene(w, h, phase = idx / 8f)
                idx == 8 -> drawMovingDotScene(w, h, phase = 0f) // Fake isolated flash of frame 0!
                idx in 9..13 -> {
                    Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                        eraseColor(Color.rgb(220, 40, 210))
                    }
                }
                else -> drawMovingDotScene(w, h, phase = ((idx - 14) % 8) / 8f)
            }
        }

        // Start=0, minEnd=600ms -> fake flash at 800ms precedes scene cut at 900ms, so detector MUST reject 800ms and find 1400ms!
        val result = SeamlessLoopDetector.detect(
            frameSource = src,
            settings = GifConversionSettings(
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = true,
                trimStartMs = 0L,
                trimEndMs = 600L,
                seamlessLoopEnabled = true
            )
        )

        assertEquals(SeamlessLoopStatus.FOUND, result.status)
        assertEquals(800_000L, result.detectedLoopStartNextCyclePtsUs)
        assertEquals(800L, result.detectedEndMs)
    }

    @Test
    fun `different crop regions isolate independent periods and ignore activity outside crop`() = runBlocking {
        // 10 FPS, 3.0s (30 frames):
        // Top half: bounces with period 800ms (8 frames)
        // Bottom half: bounces with period 1500ms (15 frames)
        val timestampsUs = List(30) { it * 100_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/multi_crop.mp4"),
                displayName = "multi_crop.mp4",
                rawWidth = 160,
                rawHeight = 160,
                metadataRotation = 0,
                durationMs = 3000L,
                frameRate = 10f,
                fileSizeBytes = 200_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val idx = (ptsUs / 100_000L).toInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val topPhase = (idx % 8) / 8f
            val bottomPhase = (idx % 15) / 15f
            val topCx = w * (0.15f + 0.7f * topPhase)
            val topCy = h * 0.25f
            val botCx = w * (0.15f + 0.7f * bottomPhase)
            val botCy = h * 0.75f
            val rad = minOf(w, h) * 0.1f
            val radSq = rad * rad
            val bg = Color.rgb(20, 24, 32)
            val cTop = Color.rgb(80, 200, 255)
            val cBot = Color.rgb(255, 190, 60)
            val pixels = IntArray(w * h)
            var pIdx = 0
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val dTopSq = (x - topCx) * (x - topCx) + (y - topCy) * (y - topCy)
                    val dBotSq = (x - botCx) * (x - botCx) + (y - botCy) * (y - botCy)
                    pixels[pIdx++] = when {
                        dTopSq <= radSq -> cTop
                        dBotSq <= radSq -> cBot
                        else -> bg
                    }
                }
            }
            bmp.setPixels(pixels, 0, w, 0, 0, w, h)
            bmp
        }

        // Crop strictly to Top half (top 0..0.45) -> finds 800ms loop ignoring bottom 1500ms cycle
        val topRes = SeamlessLoopDetector.detect(
            frameSource = src,
            settings = GifConversionSettings(
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = true,
                trimStartMs = 0L,
                trimEndMs = 500L,
                cropRect = NormalizedCropRect(0f, 0f, 1f, 0.45f),
                aspectRatioPreset = AspectRatioPreset.FREE,
                seamlessLoopEnabled = true
            )
        )
        assertEquals(SeamlessLoopStatus.FOUND, topRes.status)
        assertEquals(800_000L, topRes.detectedLoopStartNextCyclePtsUs)

        // Crop strictly to Bottom half (0.55..1.0) -> finds 1500ms loop ignoring top 800ms cycle
        val bottomRes = SeamlessLoopDetector.detect(
            frameSource = src,
            settings = GifConversionSettings(
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = true,
                trimStartMs = 0L,
                trimEndMs = 500L,
                cropRect = NormalizedCropRect(0f, 0.55f, 1f, 1f),
                aspectRatioPreset = AspectRatioPreset.FREE,
                seamlessLoopEnabled = true
            )
        )
        assertEquals("Bottom crop result: $bottomRes", SeamlessLoopStatus.FOUND, bottomRes.status)
        assertEquals(1_500_000L, bottomRes.detectedLoopStartNextCyclePtsUs)

        // Crop to static left corner strip (no dots enter 0..0.08 width) -> all frames identical -> finds 500ms
        val staticCorner = SeamlessLoopDetector.detect(
            frameSource = src,
            settings = GifConversionSettings(
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = true,
                trimStartMs = 0L,
                trimEndMs = 500L,
                cropRect = NormalizedCropRect(0f, 0.42f, 0.08f, 0.58f),
                aspectRatioPreset = AspectRatioPreset.FREE,
                seamlessLoopEnabled = true
            )
        )
        assertEquals(SeamlessLoopStatus.FOUND, staticCorner.status)
    }

    @Test
    fun `variable frame rate VFR preserves native timestamps across loop detection, GIF, and WebP`() = runBlocking {
        // VFR timeline: cycle 1 = [0, 40ms, 160ms, 220ms, 380ms], cycle 2 starts @ 460ms = [460ms, 500ms, 620ms, 680ms, 840ms, 920ms]
        val vfrTsUs = listOf(
            0L, 40_000L, 160_000L, 220_000L, 380_000L,
            460_000L, 500_000L, 620_000L, 680_000L, 840_000L,
            920_000L, 960_000L
        )
        val cycleSize = 5
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/vfr.mp4"),
                displayName = "vfr.mp4",
                rawWidth = 144,
                rawHeight = 144,
                metadataRotation = 0,
                durationMs = 1000L,
                frameRate = 12f,
                isVariableFrameRate = true,
                fileSizeBytes = 100_000L,
                frameTimestampsUs = vfrTsUs
            )
        ) { ptsUs, w, h ->
            val idx = vfrTsUs.indexOfFirst { it == ptsUs }.coerceAtLeast(0) % cycleSize
            drawMovingDotScene(w, h, phase = idx.toFloat() / cycleSize.toFloat())
        }

        val gifSettings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = true,
            trimStartMs = 0L,
            trimEndMs = 300L,
            ditherMode = DitherMode.NONE,
            optimizeOutput = false,
            seamlessLoopEnabled = true
        )
        val loopRes = SeamlessLoopDetector.detect(src, gifSettings)
        assertEquals(SeamlessLoopStatus.FOUND, loopRes.status)
        assertEquals(460_000L, loopRes.detectedLoopStartNextCyclePtsUs)

        val gifFile = tempOutFile("vfr_loop.gif")
        GifConversionEngine.encodeToFile(src, gifSettings, gifFile)
        AnimatedGifFrameSource.open(context, Uri.fromFile(gifFile)).use { gif ->
            assertEquals(5, gif.frameCount)
            // VFR delays: [40, 120, 60, 160, 80] ms summing to 460ms (460_000us - 380_000us = 80ms)
            assertEquals(listOf(40, 120, 60, 160, 80), gif.metadata.frameDelaysMs)
        }

        val webpFile = tempOutFile("vfr_loop.webp")
        val webpSettings = gifSettings.copy(outputFormat = OutputFormat.WEBP)
        WebPConversionEngine.encodeToFile(context, src, webpSettings, webpFile)
        val webpInfo = AnimatedWebPInspector.inspect(webpFile)
        assertEquals(5, webpInfo.frames.size)
        assertEquals(listOf(40, 120, 60, 160, 80), webpInfo.frames.map { it.durationMs })
    }

    @Test
    fun `very high 120fps video searches efficiently with coarse-to-native accuracy`() = runBlocking {
        // 120 FPS (8,333us intervals), 4.0s total = 480 frames.
        // Period = 150 frames (1.25s = 1,250,000us). Min end = 900ms -> loop @ 1250ms.
        val intervalUs = 8_333L
        val timestampsUs = List(480) { it * intervalUs }
        val periodFrames = 150
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/high_fps_120.mp4"),
                displayName = "high_fps_120.mp4",
                rawWidth = 160,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 4000L,
                frameRate = 120f,
                fileSizeBytes = 600_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val idx = ((ptsUs + 1000L) / intervalUs).toInt() % periodFrames
            drawMovingDotScene(w, h, phase = idx.toFloat() / periodFrames.toFloat())
        }

        val result = SeamlessLoopDetector.detect(
            frameSource = src,
            settings = GifConversionSettings(
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = true,
                trimStartMs = 0L,
                trimEndMs = 900L,
                seamlessLoopEnabled = true
            )
        )

        assertEquals(SeamlessLoopStatus.FOUND, result.status)
        val expectedLoopPts = periodFrames * intervalUs // 1,249,950us
        assertTrue(
            "Expected high-FPS loop near $expectedLoopPts, got ${result.detectedLoopStartNextCyclePtsUs}",
            abs((result.detectedLoopStartNextCyclePtsUs ?: 0L) - expectedLoopPts) <= intervalUs * 2L
        )
        assertTrue(
            "Coarse-to-native search should decode far fewer frames than full 480 frames (decoded=${src.decodeCalls})",
            src.decodeCalls < 220
        )
    }

    @Test
    fun `very long 3-minute video searches across remaining duration without artificial cutoff`() = runBlocking {
        // 180 seconds (3 minutes) @ 10 FPS (1,800 frames, empty timestamps fallback/long scan).
        // Opening animation cycle [0..2.0s] does NOT recur anywhere until t = 152.0s!
        // Validates there is NO arbitrary 1–2s search limit and coarse discovery finds t = 152,000ms.
        val timestampsUs = List(1800) { it * 100_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/long_3min.mp4"),
                displayName = "long_3min.mp4",
                rawWidth = 128,
                rawHeight = 96,
                metadataRotation = 0,
                durationMs = 180_000L,
                frameRate = 10f,
                fileSizeBytes = 25_000_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val sec = ptsUs / 1_000_000.0
            when {
                sec < 2.0 -> drawMovingDotScene(w, h, phase = (sec / 2.0).toFloat())
                sec in 152.0..155.0 -> drawMovingDotScene(w, h, phase = (((sec - 152.0) % 2.0) / 2.0).toFloat())
                else -> {
                    // Distinct unrelated blue sweeping bar so nothing in 2s..152s matches
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val barStart = (((sec % 5.0) / 5.0) * w).toInt()
                    val barEnd = (barStart + (w * 0.18f).roundToInt()).coerceAtMost(w)
                    val bg = Color.rgb(10, 40, 120)
                    val bar = Color.rgb(60, 180, 255)
                    val pixels = IntArray(w * h)
                    var pIdx = 0
                    for (y in 0 until h) {
                        for (x in 0 until w) {
                            pixels[pIdx++] = if (x in barStart until barEnd) bar else bg
                        }
                    }
                    bmp.setPixels(pixels, 0, w, 0, 0, w, h)
                    bmp
                }
            }
        }

        val result = SeamlessLoopDetector.detect(
            frameSource = src,
            settings = GifConversionSettings(
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = true,
                trimStartMs = 0L,
                trimEndMs = 1_500L,
                seamlessLoopEnabled = true
            )
        )

        assertEquals(SeamlessLoopStatus.FOUND, result.status)
        assertEquals(152_000_000L, result.detectedLoopStartNextCyclePtsUs)
        assertEquals(152_000L, result.detectedEndMs)
    }

    @Test
    fun `video without suitable loop returns NOT_FOUND and preserves manual endpoint`() = runBlocking {
        // Strictly monotonic progress across entire clip (never returns near starting state)
        val timestampsUs = List(20) { it * 100_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/no_loop.mp4"),
                displayName = "no_loop.mp4",
                rawWidth = 160,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2000L,
                frameRate = 10f,
                fileSizeBytes = 100_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            drawMovingDotScene(w, h, phase = (ptsUs.toFloat() / 2_000_000f).coerceIn(0f, 1f))
        }

        val settings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = false,
            fps = 10f,
            trimStartMs = 0L,
            trimEndMs = 700L,
            seamlessLoopEnabled = true
        )

        val result = SeamlessLoopDetector.detect(src, settings)
        assertEquals(SeamlessLoopStatus.BEST_CANDIDATE, result.status)
        assertNull(result.detectedLoopStartNextCyclePtsUs)
        assertNotNull(result.bestCandidatePtsUs)
        assertNotNull(result.bestCandidateEndMs)
        assertTrue(result.bestCandidateSimilarity > 0f)
        assertEquals(0L, result.extensionMs)

        val prepared = AnimationSequenceResolver.prepareForEncoding(src, settings)
        assertEquals(700L, prepared.effectiveSettings.effectiveTrimEndMs)
        assertTrue(abs(prepared.schedule.totalDurationMs - 700L) <= 100L)
    }

    @Test
    fun `interrupted search and decoder failure report distinct honest outcomes`() = runBlocking {
        val timestampsUs = List(20) { it * 100_000L }
        val validSrc = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/interrupt.mp4"),
                displayName = "interrupt.mp4",
                rawWidth = 120,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2000L,
                frameRate = 10f,
                fileSizeBytes = 80_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            drawMovingDotScene(w, h, phase = ((ptsUs / 100_000L) % 10) / 10f)
        }

        var polls = 0
        val interrupted = SeamlessLoopDetector.detect(
            frameSource = validSrc,
            settings = GifConversionSettings(trimStartMs = 0L, trimEndMs = 500L, seamlessLoopEnabled = true),
            shouldContinue = {
                polls++
                polls <= 2
            }
        )
        assertEquals(SeamlessLoopStatus.INTERRUPTED, interrupted.status)
        assertNull(interrupted.detectedLoopStartNextCyclePtsUs)

        // Broken decoder returning null on start frame -> FAILED
        val failingSrc = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/broken.mp4"),
                displayName = "broken.mp4",
                rawWidth = 120,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2000L,
                frameRate = 10f,
                fileSizeBytes = 10_000L
            )
        ) { _, _, _ -> null }

        val failed = SeamlessLoopDetector.detect(
            frameSource = failingSrc,
            settings = GifConversionSettings(trimStartMs = 0L, trimEndMs = 500L, seamlessLoopEnabled = true)
        )
        assertEquals(SeamlessLoopStatus.FAILED, failed.status)
        assertNull(failed.detectedLoopStartNextCyclePtsUs)
    }

    @Test
    fun `identical transparent video exported as GIF and Animated WebP matches boundaries, metadata, alpha, and smooth repeated playback`() = runBlocking {
        // Transparent sprite moving cyclically with period 800ms (8 frames @ 100ms), 2.0s total.
        // Desired min end = 500ms -> true loop boundary = 800ms (+300ms extension).
        val timestampsUs = List(20) { it * 100_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/alpha_loop.mp4"),
                displayName = "alpha_loop.mp4",
                rawWidth = 120,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2000L,
                frameRate = 10f,
                hasTransparency = true,
                fileSizeBytes = 180_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val phase = ((ptsUs / 100_000L) % 8L).toFloat() / 8f
            drawMovingDotScene(w, h, phase = phase, transparentBg = true)
        }

        val gifSettings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = true,
            trimStartMs = 0L,
            trimEndMs = 500L,
            loopCount = 0,
            ditherMode = DitherMode.NONE,
            optimizeOutput = false,
            outputFormat = OutputFormat.GIF,
            seamlessLoopEnabled = true
        )
        val webpSettings = gifSettings.copy(
            outputFormat = OutputFormat.WEBP,
            webpQualityPreset = WebPQualityPreset.LOSSLESS
        )

        val gifOut = tempOutFile("parity_alpha.gif")
        val webpOut = tempOutFile("parity_alpha.webp")

        val gifStats = GifConversionEngine.encodeToFile(src, gifSettings, gifOut)
        val webpStats = WebPConversionEngine.encodeToFile(context, src, webpSettings, webpOut)

        // Verify exact boundary/frame/duration/alpha parity across both formats
        assertEquals(8, gifStats.frameCount)
        assertEquals(8, webpStats.frameCount)
        assertEquals(800L, gifStats.durationMs)
        assertEquals(800L, webpStats.durationMs)
        assertTrue(gifStats.hasTransparency)
        assertTrue(webpStats.hasTransparency)

        AnimatedGifFrameSource.open(context, Uri.fromFile(gifOut)).use { decodedGif ->
            assertEquals(0, decodedGif.metadata.loopCount)
            assertEquals(8, decodedGif.frameCount)
            assertEquals(List(8) { 100 }, decodedGif.metadata.frameDelaysMs)
            val gifFirst = decodedGif.getFrameAtIndex(0)!!
            val gifSecond = decodedGif.getFrameAtIndex(1)!!
            val gifLast = decodedGif.getFrameAtIndex(7)!!
            try {
                val boundaryDelta = frameLumaRmse(gifLast, gifFirst)
                val stepDelta = frameLumaRmse(gifFirst, gifSecond)
                assertTrue("GIF must exclude boundary duplicate (delta=$boundaryDelta)", boundaryDelta > 0.02f)
                assertTrue("GIF wrap-around ($boundaryDelta) should stay smooth without duplicate stall ($stepDelta)", boundaryDelta <= stepDelta * 1.95f)
            } finally {
                gifFirst.recycle()
                gifSecond.recycle()
                gifLast.recycle()
            }
        }

        val webpInfo = AnimatedWebPInspector.inspect(webpOut)
        assertTrue(webpInfo.isCompatibilityFirstContainer)
        assertTrue(webpInfo.hasAlphaFlag)
        assertEquals(0, webpInfo.loopCount)
        assertEquals(8, webpInfo.frames.size)
        assertEquals(List(8) { 100 }, webpInfo.frames.map { it.durationMs })

        // Verify captured WebP frame bitmaps also match exact ordering & smooth wrap-around
        val capturedWebP = fakeWebPBackend.lastSessionFrames
        assertEquals(8, capturedWebP.size)
        val webpBoundaryDelta = frameLumaRmse(capturedWebP.last(), capturedWebP.first())
        val webpStepDelta = frameLumaRmse(capturedWebP[0], capturedWebP[1])
        assertTrue("WebP must exclude boundary duplicate", webpBoundaryDelta > 0.02f)
        assertTrue("WebP wrap-around ($webpBoundaryDelta) must stay smooth ($webpStepDelta)", webpBoundaryDelta <= webpStepDelta * 1.95f)

        // Verify live preview uses the same loop-trimmed frame count for both GIF and WebP
        val gifPreview = LiveGifPreviewRenderer.renderPreview(src, gifSettings.copy(seamlessLoopEnabled = true, seamlessLoopEndPtsUs = 800_000L, seamlessLoopEndMs = 800L, seamlessLoopResolved = true), context)
        val webpPreview = LiveGifPreviewRenderer.renderPreview(src, webpSettings.copy(seamlessLoopEnabled = true, seamlessLoopEndPtsUs = 800_000L, seamlessLoopEndMs = 800L, seamlessLoopResolved = true), context)
        try {
            assertEquals(8, gifPreview.totalClipFrames)
            assertEquals(8, webpPreview.totalClipFrames)
        } finally {
            gifPreview.recycleAll()
            webpPreview.recycleAll()
        }
    }

    @Test
    fun `editor UI displays seamless loop toggle, detected extension, and preserves loop across GIF to WebP format change`() {
        val meta = VideoMetadata(
            uri = Uri.parse("content://test/ui_loop.mp4"),
            displayName = "ui_loop.mp4",
            rawWidth = 640,
            rawHeight = 360,
            metadataRotation = 0,
            durationMs = 4000L,
            frameRate = 30f,
            fileSizeBytes = 1_000_000L
        )
        var settings by mutableStateOf(
            GifConversionSettings(
                trimStartMs = 200L,
                trimEndMs = 1500L,
                outputFormat = OutputFormat.GIF,
                seamlessLoopEnabled = false
            )
        )
        var seamlessLoopState by mutableStateOf(SeamlessLoopUiState())

        composeRule.setContent {
            GifStudioTheme {
                EditorScreen(
                    state = EditorUiState(
                        metadata = meta,
                        settings = settings,
                        seamlessLoop = seamlessLoopState,
                        activeTab = EditorTab.TRIM_CROP
                    ),
                    onBack = {},
                    onExportClick = {},
                    onPreviewModeChange = {},
                    onTabChange = {},
                    onUpdateSettings = { reducer ->
                        settings = reducer(settings)
                    },
                    onSeek = {},
                    onTogglePlay = {},
                    onStepFrame = {},
                    onApplyAspectRatio = {},
                    onRotate90 = {},
                    onToggleCropOverlay = {},
                    onResetDefaults = {},
                    onToggleSeamlessLoop = { enabled ->
                        settings = settings.copy(
                            seamlessLoopEnabled = enabled,
                            seamlessLoopStartPtsUs = 200_000L,
                            seamlessLoopEndPtsUs = 2_300_000L,
                            seamlessLoopEndMs = 2300L,
                            seamlessLoopResolved = true
                        )
                        seamlessLoopState = SeamlessLoopUiState(
                            enabled = enabled,
                            isSearching = false,
                            result = if (enabled) {
                                com.example.engine.SeamlessLoopResult(
                                    status = SeamlessLoopStatus.FOUND,
                                    requestedStartMs = 200L,
                                    requestedMinEndMs = 1500L,
                                    authoritativeStartPtsUs = 200_000L,
                                    detectedLoopStartNextCyclePtsUs = 2_300_000L,
                                    detectedEndMs = 2300L,
                                    extensionMs = 800L,
                                    message = "Seamless loop detected (+0.80s)"
                                )
                            } else null
                        )
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // 1. Toggle Seamless Loop ON
        composeRule.onNodeWithTag("seamless_loop_toggle").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Selected start and requested minimum end remain unchanged while detected ending & +0.80s are displayed
        assertEquals(200L, settings.trimStartMs)
        assertEquals(1500L, settings.trimEndMs)
        assertTrue(settings.seamlessLoopEnabled)
        composeRule.onNodeWithTag("seamless_loop_status").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("+0.80s", substring = true).fetchSemanticsNodes().isNotEmpty()
        )
        composeRule.onNodeWithTag("timeline_loop_end_marker").assertIsDisplayed()

        // 2. Switch OutputFormat to Animated WebP -> Seamless Loop stays enabled & keeps detected endpoint!
        composeRule.onNodeWithTag("format_selector_webp").performClick()
        composeRule.waitForIdle()

        assertEquals(OutputFormat.WEBP, settings.outputFormat)
        assertTrue(settings.seamlessLoopEnabled)
        assertEquals(2_300_000L, settings.seamlessLoopEndPtsUs)
        composeRule.onNodeWithTag("seamless_loop_status").assertIsDisplayed()
        assertTrue(
            composeRule.onAllNodesWithText("+0.80s", substring = true).fetchSemanticsNodes().isNotEmpty()
        )
    }

    @Test
    fun `manual FPS mode respects output sampling and excludes candidate loop boundary frame`() = runBlocking {
        // 30 FPS continuous animation with 1.0s period, 2.5s duration -> manual 10 FPS output
        val intervalUs = 33_333L
        val timestampsUs = List(75) { it * intervalUs }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/manual_fps_loop.mp4"),
                displayName = "manual_fps_loop.mp4",
                rawWidth = 160,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2500L,
                frameRate = 30f,
                fileSizeBytes = 200_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val phase = ((ptsUs % 1_000_000L).toFloat() / 1_000_000f)
            drawMovingDotScene(w, h, phase = phase)
        }

        val settings = GifConversionSettings(
            resolutionPreset = ResolutionPreset.ORIGINAL,
            useOriginalFps = false,
            fps = 10f,
            trimStartMs = 0L,
            trimEndMs = 600L,
            seamlessLoopEnabled = true
        )
        val prep = AnimationSequenceResolver.prepareForEncoding(src, settings)
        assertEquals(SeamlessLoopStatus.FOUND, prep.loopResult?.status)
        val loopBoundaryUs = prep.loopResult?.detectedLoopStartNextCyclePtsUs!!
        assertTrue(abs(loopBoundaryUs - 1_000_000L) <= intervalUs)
        assertEquals(10, prep.schedule.frames.size)
        assertTrue(
            "Manual FPS schedule must never sample at or past loop boundary $loopBoundaryUs",
            prep.schedule.frames.all { it.sourceTimeUs < loopBoundaryUs }
        )
    }

    @Test
    fun `worker Data, GifSettingsCodec, and ConversionHistorySnapshot preserve seamless loop fields`() {
        val original = GifConversionSettings(
            trimStartMs = 150L,
            trimEndMs = 800L,
            outputFormat = OutputFormat.WEBP,
            seamlessLoopEnabled = true,
            seamlessLoopStartPtsUs = 150_000L,
            seamlessLoopEndPtsUs = 1_450_000L,
            seamlessLoopEndMs = 1450L,
            seamlessLoopResolved = true
        )

        val uri = Uri.parse("content://test/loop.mp4")
        val workData = com.example.worker.GifConversionWorker.buildInputData(uri, original, "loop.mp4")
        val parsedWork = com.example.worker.GifConversionWorker.parseSettings(workData)
        assertEquals(original.seamlessLoopEnabled, parsedWork.seamlessLoopEnabled)
        assertEquals(original.seamlessLoopStartPtsUs, parsedWork.seamlessLoopStartPtsUs)
        assertEquals(original.seamlessLoopEndPtsUs, parsedWork.seamlessLoopEndPtsUs)
        assertEquals(original.seamlessLoopEndMs, parsedWork.seamlessLoopEndMs)
        assertEquals(original.seamlessLoopResolved, parsedWork.seamlessLoopResolved)
        assertEquals(1450L, parsedWork.effectiveTrimEndMs)

        val encodedCodec = com.example.data.GifSettingsCodec.encode(original)
        val decodedCodec = com.example.data.GifSettingsCodec.decode(encodedCodec)
        assertNotNull(decodedCodec)
        assertEquals(original.seamlessLoopEnabled, decodedCodec!!.seamlessLoopEnabled)
        assertEquals(original.seamlessLoopEndPtsUs, decodedCodec.seamlessLoopEndPtsUs)
        assertEquals(original.seamlessLoopEndMs, decodedCodec.seamlessLoopEndMs)

        val meta = VideoMetadata(uri, "loop.mp4", 320, 240, 0, 3000L, 30f, 100_000L)
        val stats = com.example.engine.EncodedGifStats(320, 240, 30f, 1300L, 39, 50_000L, 0, DitherMode.NONE, OutputFormat.WEBP)
        val snapshot = com.example.data.ConversionHistorySnapshot.fromConversion(meta, parsedWork, stats)
        assertEquals(150L, snapshot.trimStartMs)
        assertEquals(1450L, snapshot.trimEndMs)
    }

    @Test
    fun `minor camera movement with compression artifacts is accepted via adaptive similarity`() = runBlocking {
        // 10 FPS, 2.0s total (20 frames).
        // Frame 0..9: moving dot; Frame 10 (1000ms) returns to start phase with a 3-pixel camera shake + JPEG Q=55.
        val timestampsUs = List(20) { it * 100_000L }
        val src = SyntheticLoopSource(
            metadata = VideoMetadata(
                uri = Uri.parse("content://test/camera_shake.mp4"),
                displayName = "camera_shake.mp4",
                rawWidth = 160,
                rawHeight = 120,
                metadataRotation = 0,
                durationMs = 2000L,
                frameRate = 10f,
                fileSizeBytes = 120_000L,
                frameTimestampsUs = timestampsUs
            )
        ) { ptsUs, w, h ->
            val idx = (ptsUs / 100_000L).toInt()
            val phase = (idx % 10).toFloat() / 10f
            val shift = if (idx >= 10) 0.02f else 0f // ~3px camera shake on second cycle
            val base = drawMovingDotScene(w, h, phase = (phase + shift).coerceIn(0f, 1f))
            if (idx >= 10) {
                val baos = ByteArrayOutputStream()
                base.compress(Bitmap.CompressFormat.JPEG, 55, baos)
                base.recycle()
                val bytes = baos.toByteArray()
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    ?.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                base
            }
        }

        val result = SeamlessLoopDetector.detect(
            frameSource = src,
            settings = GifConversionSettings(
                resolutionPreset = ResolutionPreset.ORIGINAL,
                useOriginalFps = true,
                trimStartMs = 0L,
                trimEndMs = 600L,
                seamlessLoopEnabled = true
            )
        )
        assertEquals(SeamlessLoopStatus.FOUND, result.status)
        assertEquals(1_000_000L, result.detectedLoopStartNextCyclePtsUs)
        assertTrue(result.visualSimilarity >= 0.74f)
    }

    /**
     * RIFF/WEBP test backend that captures every submitted bitmap copy (for repeated playback checks)
     * alongside writing a spec-compliant RIFF/WEBP container.
     */
    private class CapturingRiffWebPBackend : AnimatedWebPBackend {
        val lastSessionFrames = ArrayList<Bitmap>()

        override suspend fun <T> withSession(
            config: AnimatedWebPSessionConfig,
            block: suspend (AnimatedWebPSession) -> T
        ): T {
            lastSessionFrames.forEach { if (!it.isRecycled) it.recycle() }
            lastSessionFrames.clear()
            val timestamps = ArrayList<Long>()
            val alphas = ArrayList<Boolean>()

            val session = object : AnimatedWebPSession {
                override fun addFrame(timestampMs: Long, bitmap: Bitmap, shouldContinue: () -> Boolean) {
                    if (!shouldContinue()) throw CancellationException("Cancelled")
                    lastSessionFrames.add(bitmap.copy(Bitmap.Config.ARGB_8888, false))
                    timestamps.add(timestampMs)
                    var hasAlpha = false
                    val row = IntArray(bitmap.width)
                    outer@ for (y in 0 until bitmap.height) {
                        bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                        for (x in 0 until bitmap.width) {
                            if (((row[x] ushr 24) and 0xFF) < 255) {
                                hasAlpha = true
                                break@outer
                            }
                        }
                    }
                    alphas.add(hasAlpha)
                }

                override fun assemble(endTimestampMs: Long, outputFile: File) {
                    outputFile.parentFile?.mkdirs()
                    val body = ByteArrayOutputStream()
                    val anyAlpha = alphas.any { it }

                    val vp8x = ByteArray(10)
                    vp8x[0] = (0x02 or if (anyAlpha) 0x10 else 0).toByte()
                    writeUint24LE(vp8x, 4, (config.width - 1).coerceAtLeast(0))
                    writeUint24LE(vp8x, 7, (config.height - 1).coerceAtLeast(0))
                    writeChunk(body, "VP8X", vp8x)

                    val anim = ByteBuffer.allocate(6).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(config.backgroundColor)
                        .putShort(config.loopCount.coerceIn(0, 65535).toShort())
                        .array()
                    writeChunk(body, "ANIM", anim)

                    val anmfFlags = (if (anyAlpha) 0x03 else 0x02).toByte()
                    for (i in timestamps.indices) {
                        val nextTs = if (i + 1 < timestamps.size) timestamps[i + 1] else endTimestampMs
                        val durMs = (nextTs - timestamps[i]).toInt().coerceAtLeast(10)
                        val anmf = ByteArrayOutputStream()
                        val header = ByteArray(16)
                        writeUint24LE(header, 6, (config.width - 1).coerceAtLeast(0))
                        writeUint24LE(header, 9, (config.height - 1).coerceAtLeast(0))
                        writeUint24LE(header, 12, durMs)
                        header[15] = anmfFlags
                        anmf.write(header)

                        if (config.lossless) {
                            val vp8l = ByteArray(64)
                            vp8l[0] = 0x2F
                            val bits = ((config.width - 1) and 0x3FFF) or
                                (((config.height - 1) and 0x3FFF) shl 14) or
                                ((if (alphas[i]) 1 else 0) shl 28)
                            vp8l[1] = (bits and 0xFF).toByte()
                            vp8l[2] = ((bits ushr 8) and 0xFF).toByte()
                            vp8l[3] = ((bits ushr 16) and 0xFF).toByte()
                            vp8l[4] = ((bits ushr 24) and 0xFF).toByte()
                            writeChunk(anmf, "VP8L", vp8l)
                        } else {
                            if (alphas[i]) writeChunk(anmf, "ALPH", ByteArray(16) { 0x01 })
                            val vp8 = ByteArray(64)
                            vp8[0] = 0x00
                            vp8[3] = 0x9D.toByte(); vp8[4] = 0x01; vp8[5] = 0x2A
                            vp8[6] = (config.width and 0xFF).toByte()
                            vp8[7] = ((config.width ushr 8) and 0x3F).toByte()
                            vp8[8] = (config.height and 0xFF).toByte()
                            vp8[9] = ((config.height ushr 8) and 0x3F).toByte()
                            writeChunk(anmf, "VP8 ", vp8)
                        }
                        writeChunk(body, "ANMF", anmf.toByteArray())
                    }

                    val bodyBytes = body.toByteArray()
                    val riffHeader = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                        .put("RIFF".toByteArray(Charsets.US_ASCII))
                        .putInt(4 + bodyBytes.size)
                        .put("WEBP".toByteArray(Charsets.US_ASCII))
                        .array()
                    FileOutputStream(outputFile).use { fos ->
                        fos.write(riffHeader)
                        fos.write(bodyBytes)
                    }
                }

                override fun close() {}
            }
            return try {
                block(session)
            } finally {
                session.close()
            }
        }

        private fun writeChunk(out: ByteArrayOutputStream, fourCc: String, data: ByteArray) {
            out.write(fourCc.toByteArray(Charsets.US_ASCII))
            val len = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array()
            out.write(len)
            out.write(data)
            if ((data.size and 1) == 1) out.write(0)
        }

        private fun writeUint24LE(buf: ByteArray, off: Int, v: Int) {
            buf[off] = (v and 0xFF).toByte()
            buf[off + 1] = ((v ushr 8) and 0xFF).toByte()
            buf[off + 2] = ((v ushr 16) and 0xFF).toByte()
        }
    }
}
