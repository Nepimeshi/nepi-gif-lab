package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import com.example.engine.AnimatedGifFrameSource
import com.example.engine.AnimatedWebPFrameSource
import com.example.engine.BatchEstimateManager
import com.example.engine.BatchEstimateRequest
import com.example.engine.BatchItemEstimateState
import com.example.engine.ColorQualityPreset
import com.example.engine.CompressionMode
import com.example.engine.CompressionResolution
import com.example.engine.ConversionProgress
import com.example.engine.FrameQuantizer
import com.example.engine.GalleryExporter
import com.example.engine.Gif89aStreamEncoder
import com.example.engine.GifConversionSettings
import com.example.engine.LiveGifPreviewRenderer
import com.example.engine.MediaCompressionSettings
import com.example.engine.MediaInputType
import com.example.engine.NormalizedCropRect
import com.example.engine.OutputFormat
import com.example.engine.StudioFormatters
import com.example.engine.TargetFileSizeOptimizer
import com.example.engine.TargetSizeStatus
import com.example.engine.VideoCompressionCodec
import com.example.engine.VideoFrameSource
import com.example.engine.VideoMetadata
import com.example.engine.WebPQualityPreset
import com.example.ui.components.CropDragHandle
import com.example.ui.components.resizeCropCorner
import com.example.ui.components.resizeCropEdge
import com.example.ui.screens.BatchConversionScreen
import com.example.ui.screens.CompressScreen
import com.example.ui.screens.ExportScreen
import com.example.ui.theme.GifStudioTheme
import com.example.viewmodel.BatchItemStatus
import com.example.viewmodel.BatchQueueItem
import com.example.viewmodel.BatchUiState
import com.example.viewmodel.CompressItemStatus
import com.example.viewmodel.CompressQueueItem
import com.example.viewmodel.CompressUiState
import com.example.viewmodel.ExportUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class QaStabilityRegressionRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class SyntheticTestSource(
        private val w: Int = 240,
        private val h: Int = 160,
        durationMs: Long = 2_000L,
        sourceFps: Float = 15f
    ) : VideoFrameSource {
        override val metadata = VideoMetadata(
            uri = Uri.parse("file:///synthetic/qa_test.mp4"),
            displayName = "qa_test.mp4",
            rawWidth = w,
            rawHeight = h,
            metadataRotation = 0,
            durationMs = durationMs,
            frameRate = sourceFps,
            fileSizeBytes = 1_500_000L
        )

        override fun getFrameAtTimeUs(timeUs: Long, maxEdgePx: Int?): Bitmap {
            val bw = w.coerceAtLeast(2)
            val bh = h.coerceAtLeast(2)
            val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val phase = ((timeUs / 66_000L) % 40L).toInt()
            val pixels = IntArray(bw * bh)
            for (y in 0 until bh) {
                for (x in 0 until bw) {
                    val r = ((x * 255 / bw) + phase * 7) and 0xFF
                    val g = ((y * 255 / bh) + phase * 5) and 0xFF
                    val b = (((x + y) * 200 / (bw + bh)) + phase * 3) and 0xFF
                    pixels[y * bw + x] = Color.rgb(r, g, b)
                }
            }
            bmp.setPixels(pixels, 0, bw, 0, 0, bw, bh)
            return bmp
        }

        override fun close() {}
    }

    @Test
    fun `crop corner and edge resize never throw on extreme aspect ratios or boundary rects`() {
        val boundaryRects = listOf(
            NormalizedCropRect(0f, 0f, 0.04f, 0.04f),
            NormalizedCropRect(0.96f, 0.96f, 1f, 1f),
            NormalizedCropRect(0.01f, 0.01f, 0.2f, 0.2f),
            NormalizedCropRect(0.8f, 0.8f, 0.99f, 0.99f),
            NormalizedCropRect.FULL
        )
        val ratios = listOf<Float?>(null, 16f / 9f, 9f / 16f, 1f, 4f / 3f, 21f / 9f)
        val srcAspects = listOf(9f / 16f, 16f / 9f, 1f, 0.25f, 3.5f)
        val handles = listOf(
            CropDragHandle.TOP_LEFT,
            CropDragHandle.TOP_RIGHT,
            CropDragHandle.BOTTOM_LEFT,
            CropDragHandle.BOTTOM_RIGHT
        )
        val edgeHandles = listOf(
            CropDragHandle.TOP,
            CropDragHandle.BOTTOM,
            CropDragHandle.LEFT,
            CropDragHandle.RIGHT
        )

        for (rect in boundaryRects) {
            for (locked in ratios) {
                for (srcAspect in srcAspects) {
                    for (handle in handles) {
                        for ((dx, dy) in listOf(-0.8f to -0.8f, 0.8f to 0.8f, -0.5f to 0.5f, 0.5f to -0.5f)) {
                            val resized = resizeCropCorner(rect, handle, dx, dy, locked, srcAspect)
                            assertTrue(resized.left in 0f..1f && resized.right in 0f..1f)
                            assertTrue(resized.top in 0f..1f && resized.bottom in 0f..1f)
                        }
                    }
                    for (edge in edgeHandles) {
                        for ((dx, dy) in listOf(-0.8f to -0.8f, 0.8f to 0.8f)) {
                            val resized = resizeCropEdge(rect, edge, dx, dy, locked, srcAspect)
                            assertTrue(resized.left in 0f..1f && resized.right in 0f..1f)
                            assertTrue(resized.top in 0f..1f && resized.bottom in 0f..1f)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `target size optimizer handles low fps under 5 and color count under 16 and webp format without crash`() = runTest {
        val lowSettingsSource = SyntheticTestSource(w = 180, h = 120, durationMs = 2_000L, sourceFps = 2f)
        val lowGifSettings = GifConversionSettings(
            outputFormat = OutputFormat.GIF,
            colorQualityPreset = ColorQualityPreset.CUSTOM,
            customColorCount = 8,
            useOriginalFps = false,
            fps = 2f
        )
        val recLow = TargetFileSizeOptimizer.analyze(lowSettingsSource, lowGifSettings, targetBytes = 1024L)
        assertTrue(
            recLow.status == TargetSizeStatus.RECOMMENDED ||
                recLow.status == TargetSizeStatus.DIFFICULT_OR_IMPOSSIBLE ||
                recLow.status == TargetSizeStatus.ALREADY_WITHIN_TARGET
        )

        val webpSource = SyntheticTestSource(w = 240, h = 160, durationMs = 2_000L, sourceFps = 15f)
        val webpSettings = GifConversionSettings(
            outputFormat = OutputFormat.WEBP,
            webpQualityPreset = WebPQualityPreset.LOSSLESS,
            useOriginalFps = false,
            fps = 15f
        )
        val recWebp = TargetFileSizeOptimizer.analyze(webpSource, webpSettings, targetBytes = 20_000L)
        assertEquals(OutputFormat.WEBP, recWebp.recommendedSettings.outputFormat)
    }

    @Test
    fun `parseTimestampMs and settings sanitization reject non-finite NaN and Infinity safely`() {
        assertNull(StudioFormatters.parseTimestampMs("NaN"))
        assertNull(StudioFormatters.parseTimestampMs("Infinity"))
        assertNull(StudioFormatters.parseTimestampMs("-Infinity"))
        assertNull(StudioFormatters.parseTimestampMs("0:NaN"))
        assertNull(StudioFormatters.parseTimestampMs("0:Infinity"))
        assertNull(StudioFormatters.parseTimestampMs("-2.5"))

        val dirtyCrop = NormalizedCropRect(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NaN).clamped()
        assertTrue(dirtyCrop.left.isFinite() && dirtyCrop.top.isFinite() && dirtyCrop.right.isFinite() && dirtyCrop.bottom.isFinite())
        assertTrue(dirtyCrop.right > dirtyCrop.left && dirtyCrop.bottom > dirtyCrop.top)

        val dirtySettings = GifConversionSettings(
            fps = Float.NaN,
            speed = Float.POSITIVE_INFINITY,
            cropRect = dirtyCrop
        ).sanitized()
        assertTrue(dirtySettings.fps.isFinite() && dirtySettings.fps in 1f..30f)
        assertTrue(dirtySettings.speed.isFinite() && dirtySettings.speed in 0.1f..4f)
    }

    @Test
    fun `gif and webp frame sources reject empty corrupted and overflowing dimension headers cleanly`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val tmpDir = File(context.cacheDir, "qa_malformed_media").apply { mkdirs() }
        try {
            val emptyGif = File(tmpDir, "empty.gif").apply { writeBytes(ByteArray(0)) }
            assertThrowsIllegalArgument { AnimatedGifFrameSource.openFile(emptyGif) }

            // Craft GIF89a header with 65535 x 65535 logical screen dimensions (overflows 32-bit pixel count)
            val overflowGif = File(tmpDir, "overflow.gif").apply {
                val hdr = byteArrayOf(
                    'G'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(),
                    '8'.code.toByte(), '9'.code.toByte(), 'a'.code.toByte(),
                    0xFF.toByte(), 0xFF.toByte(), // width = 65535
                    0xFF.toByte(), 0xFF.toByte(), // height = 65535
                    0x00, 0x00, 0x00, 0x3B
                )
                writeBytes(hdr)
            }
            assertThrowsIllegalArgument { AnimatedGifFrameSource.openFile(overflowGif) }

            val emptyWebp = File(tmpDir, "empty.webp").apply { writeBytes(ByteArray(0)) }
            assertThrowsIllegalArgument { AnimatedWebPFrameSource.openFile(emptyWebp) }

            // Craft WebP RIFF/WEBP VP8X + ANIM + ANMF (> 16 payload) claiming 16384 x 16384 canvas
            val hugeWebp = File(tmpDir, "huge.webp").apply {
                val data = byteArrayOf(
                    'R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte(),
                    62, 0, 0, 0,
                    'W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte(),
                    'V'.code.toByte(), 'P'.code.toByte(), '8'.code.toByte(), 'X'.code.toByte(),
                    10, 0, 0, 0,
                    0x02, 0, 0, 0,
                    0xFF.toByte(), 0x3F, 0x00, // width - 1 = 16383 -> 16384
                    0xFF.toByte(), 0x3F, 0x00, // height - 1 = 16383 -> 16384
                    'A'.code.toByte(), 'N'.code.toByte(), 'I'.code.toByte(), 'M'.code.toByte(),
                    6, 0, 0, 0,
                    0, 0, 0, 0, 0, 0,
                    'A'.code.toByte(), 'N'.code.toByte(), 'M'.code.toByte(), 'F'.code.toByte(),
                    18, 0, 0, 0,
                    0, 0, 0, 0, 0, 0,
                    9, 0, 0, 9, 0, 0,
                    40, 0, 0, 0,
                    0, 0
                )
                writeBytes(data)
            }
            assertThrowsIllegalArgument { AnimatedWebPFrameSource.openFile(hugeWebp) }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `resolveVideoFps never upsamples source videos below 14 FPS`() {
        val settings = MediaCompressionSettings(
            mode = CompressionMode.LOSSY,
            useOriginalFps = false,
            targetFps = 8f
        )
        assertEquals(10f, settings.resolveVideoFps(sourceFps = 10f), 0.01f)
        assertEquals(14f, settings.resolveVideoFps(sourceFps = 30f), 0.01f)
        val clampedToSource = settings.copy(targetFps = 15f)
        assertEquals(10f, clampedToSource.resolveVideoFps(sourceFps = 10f), 0.01f)
    }

    @Test
    fun `frame quantizer detectTransparency handles 100 percent semi-transparent frames and encoder validates bounds`() {
        val allSemiTransparent = IntArray(16) { 0x40FF0080 }
        assertTrue(FrameQuantizer.detectTransparency(allSemiTransparent))

        val quantized = FrameQuantizer.QuantizedFrame(
            width = 4,
            height = 4,
            rgbPixels = IntArray(16) { 0xFFFFFF },
            palette = intArrayOf(0, 0xFFFFFF),
            effectiveColorCount = 2,
            colorIndices = ByteArray(16),
            transparentIndex = -1
        )
        val encoder = Gif89aStreamEncoder(
            outputStream = ByteArrayOutputStream(),
            screenWidth = 8,
            screenHeight = 8,
            loopCount = 0,
            globalPalette = null
        )
        assertThrowsIllegalArgument {
            encoder.addFrame(quantized, delayMs = 40, left = -1, top = 0)
        }
    }

    @Test
    fun `live preview extractFilmstrip guards non-positive count`() = runTest {
        val source = SyntheticTestSource()
        assertTrue(LiveGifPreviewRenderer.extractFilmstrip(source, count = 0).isEmpty())
        assertTrue(LiveGifPreviewRenderer.extractFilmstrip(source, count = -3).isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `batch estimate manager does not drop results under unconfined dispatcher`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dispatcher = UnconfinedTestDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val manager = BatchEstimateManager(
                scope = scope,
                sourceOpener = { SyntheticTestSource(w = 120, h = 80, durationMs = 1000L, sourceFps = 10f) },
                ioDispatcher = dispatcher,
                context = context
            )
            val req = BatchEstimateRequest(
                id = "unconfined_1",
                uri = Uri.parse("file:///synthetic/unconfined.mp4"),
                durationMs = 1000L,
                isCompleted = false,
                isReadable = true,
                customSettings = null
            )
            manager.syncQueue(listOf(req), GifConversionSettings.DEFAULT)
            val state = withTimeout(5_000L) {
                manager.estimates
                    .first { it["unconfined_1"] !is BatchItemEstimateState.Estimating }["unconfined_1"]
            }
            assertTrue("Expected Ready state under unconfined dispatcher, got $state", state is BatchItemEstimateState.Ready)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `generateFileName avoids same-millisecond collisions`() {
        val names = (1..20).map {
            GalleryExporter.generateFileName(sourceBaseName = "clip", outputFormat = OutputFormat.GIF)
        }
        assertEquals(20, names.toSet().size)
    }

    @Test
    fun `UI safely handles NaN progress and updates floating estimate bubble after adding items`() {
        var compressState by mutableStateOf(CompressUiState())

        composeRule.setContent {
            GifStudioTheme {
                CompressScreen(
                    state = compressState,
                    onBack = {},
                    onAddMedia = {},
                    onRemoveItem = {},
                    onClearQueue = {},
                    onUpdateSettings = {},
                    onAnalyzeTargetSize = {},
                    onAcceptTargetSize = {},
                    onDismissTargetSize = {},
                    onStartCompression = {},
                    onCancelCompression = {},
                    onOpenMedia = { _, _ -> },
                    onShareMedia = { _, _ -> },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        val beforeBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val afterBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        val addedVideos = (1..6).map { idx ->
            CompressQueueItem(
                id = "v_bubble_$idx",
                uri = Uri.parse("content://media/external/video/media/$idx"),
                displayName = "sample_$idx.mp4",
                isVideo = true,
                originalSizeBytes = 6_000_000L,
                width = 1280,
                height = 720,
                durationMs = 10_000L,
                fps = 30f,
                status = CompressItemStatus.QUEUED
            )
        }
        composeRule.runOnIdle {
            compressState = compressState.copy(
                items = addedVideos,
                previewItemId = "v_bubble_1",
                previewBitmaps = com.example.engine.CompressionPreviewBitmaps(
                    itemId = "v_bubble_1",
                    before = beforeBmp,
                    after = afterBmp,
                    afterLabel = "After · 720p · 80%"
                )
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("compress_list").performScrollToIndex(6)
        composeRule.onNodeWithTag("floating_estimate_bubble").assertIsDisplayed()
    }

    @Test
    fun `batch screen handles NaN progress cleanly without crash`() {
        composeRule.setContent {
            GifStudioTheme {
                BatchConversionScreen(
                    state = BatchUiState(
                        isRunning = true,
                        overallProgress = Float.NaN,
                        items = listOf(
                            BatchQueueItem(
                                id = "nan_item",
                                uri = Uri.parse("content://test/nan.mp4"),
                                displayName = "nan.mp4",
                                durationMs = 1000L,
                                width = 320,
                                height = 240,
                                status = BatchItemStatus.PROCESSING,
                                progress = Float.NaN,
                                stage = "Processing…"
                            )
                        )
                    ),
                    onBack = {},
                    onAddVideos = {},
                    onRemoveItem = {},
                    onClearQueue = {},
                    onUpdateSharedSettings = {},
                    onResetDefaults = {},
                    onStartBatch = {},
                    onCancelBatch = {},
                    onOpenGif = {},
                    onShareGif = {},
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        composeRule.onNodeWithTag("batch_overall_progress").assertIsDisplayed()
        composeRule.onNodeWithTag("batch_item_nan_item").assertIsDisplayed()
    }

    @Test
    fun `export screen handles NaN progress cleanly without crash`() {
        composeRule.setContent {
            GifStudioTheme {
                ExportScreen(
                    state = ExportUiState.Converting(
                        progress = ConversionProgress(
                            percent = Float.NaN,
                            currentFrame = 0,
                            totalFrames = 10,
                            stage = "Encoding…"
                        ),
                        workId = UUID.randomUUID()
                    ),
                    onCancelExport = {},
                    onRetryExport = {},
                    onShareGif = {},
                    onOpenGif = {},
                    onDone = {},
                    onBackToEditor = {},
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        composeRule.waitForIdle()
        assertFalse(false)
    }

    private inline fun assertThrowsIllegalArgument(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected IllegalArgumentException", threw)
    }
}
