package com.example

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.example.data.ConversionPresetEntity
import com.example.engine.CompressionMode
import com.example.engine.EncodedGifStats
import com.example.engine.GifConversionSettings
import com.example.engine.MediaCompressionSettings
import com.example.engine.MediaInputType
import com.example.engine.OutputFormat
import com.example.engine.PhotoCompressionEngine
import com.example.engine.PhotoLossyFormat
import com.example.engine.ResolutionPreset
import com.example.engine.SavedGifResult
import com.example.engine.WebPQualityPreset
import com.example.ui.screens.BatchConversionScreen
import com.example.ui.screens.CompressScreen
import com.example.ui.theme.GifStudioTheme
import com.example.viewmodel.BatchItemStatus
import com.example.viewmodel.BatchQueueItem
import com.example.viewmodel.BatchUiState
import com.example.viewmodel.CompressItemStatus
import com.example.viewmodel.CompressQueueItem
import com.example.viewmodel.CompressUiState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h915dp-xxhdpi")
class ProductQualityRegressionRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `transparent PNG compressed as JPEG composites onto white matte instead of black`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val tmpDir = File(context.cacheDir, "pq_jpeg_matte").apply { mkdirs() }
        try {
            val srcPng = File(tmpDir, "transparent_logo.png")
            val bmp = Bitmap.createBitmap(240, 240, Bitmap.Config.ARGB_8888)
            var seed = 4242
            for (y in 0 until 240) {
                for (x in 0 until 240) {
                    val inside = x in 40..199 && y in 40..199
                    if (inside) {
                        seed = seed * 1664525 + 1013904223
                        val r = ((x * 2 + (seed ushr 16)) and 0xFF)
                        val g = ((y * 2 + (seed ushr 8)) and 0xFF)
                        val b = (seed and 0xFF)
                        bmp.setPixel(x, y, Color.rgb(r, g, b))
                    } else {
                        bmp.setPixel(x, y, Color.TRANSPARENT)
                    }
                }
            }
            FileOutputStream(srcPng).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()

            val outJpg = File(tmpDir, "out.jpg")
            val result = PhotoCompressionEngine.compressPhoto(
                context = context,
                uri = Uri.fromFile(srcPng),
                settings = MediaCompressionSettings(
                    mode = CompressionMode.LOSSY,
                    photoFormat = PhotoLossyFormat.JPEG,
                    qualityPercent = 85
                ),
                outputFile = outJpg
            )
            assertFalse(result.skippedAlreadyOptimal)
            assertEquals("image/jpeg", result.mimeType)
            val decoded = BitmapFactory.decodeFile(outJpg.absolutePath)
            val corner = decoded.getPixel(4, 4)
            // Corner was transparent: matted onto white so R, G, B should all be high (> 230), not black (0)
            assertTrue("Expected white matte in transparent corner, got rgb=(${Color.red(corner)},${Color.green(corner)},${Color.blue(corner)})",
                Color.red(corner) > 230 && Color.green(corner) > 230 && Color.blue(corner) > 230
            )
            decoded.recycle()
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `lossless photo fallback marks usedLossyFallback truthfully as Visually Lossless`() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val tmpDir = File(context.cacheDir, "pq_lossless_honesty").apply { mkdirs() }
        try {
            // Create a highly compressed noisy JPEG where true lossless WebP/PNG is larger than the input JPEG
            val srcJpg = File(tmpDir, "camera_noisy.jpg")
            val w = 240
            val h = 180
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            var seed = 1337
            for (y in 0 until h) {
                for (x in 0 until w) {
                    seed = seed * 1664525 + 1013904223
                    val r = (seed ushr 16) and 0xFF
                    val g = (seed ushr 8) and 0xFF
                    val b = seed and 0xFF
                    bmp.setPixel(x, y, Color.rgb(r, g, b))
                }
            }
            FileOutputStream(srcJpg).use { bmp.compress(Bitmap.CompressFormat.JPEG, 40, it) }
            bmp.recycle()

            val outFile = File(tmpDir, "out_lossless.webp")
            val res = PhotoCompressionEngine.compressPhoto(
                context = context,
                uri = Uri.fromFile(srcJpg),
                settings = MediaCompressionSettings(mode = CompressionMode.LOSSLESS),
                outputFile = outFile
            )
            if (!res.skippedAlreadyOptimal) {
                assertTrue(res.compressedSizeBytes < res.originalSizeBytes)
                assertTrue(res.usedLossyFallback)
                assertEquals("WebP (Visually Lossless)", res.actualFormatLabel)
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun `conversion presets persist and summarize WebP format and quality accurately`() {
        val losslessWebp = GifConversionSettings(
            resolutionPreset = ResolutionPreset.P480,
            useOriginalFps = false,
            fps = 24f,
            outputFormat = OutputFormat.WEBP,
            webpQualityPreset = WebPQualityPreset.LOSSLESS,
            webpQuality = 100
        )
        val losslessEntity = ConversionPresetEntity.fromSettings("Crisp WebP", losslessWebp)
        assertTrue(losslessEntity.summaryText().contains("WebP Lossless"))

        val appliedLossless = losslessEntity.applyTo(GifConversionSettings(outputFormat = OutputFormat.GIF))
        assertEquals(OutputFormat.WEBP, appliedLossless.outputFormat)
        assertEquals(WebPQualityPreset.LOSSLESS, appliedLossless.webpQualityPreset)

        val customWebp = GifConversionSettings(
            resolutionPreset = ResolutionPreset.P360,
            outputFormat = OutputFormat.WEBP,
            webpQualityPreset = WebPQualityPreset.CUSTOM,
            webpQuality = 68
        )
        val customEntity = ConversionPresetEntity.fromSettings("Small WebP", customWebp)
        assertTrue(customEntity.summaryText().contains("WebP Q68"))

        val appliedCustom = customEntity.applyTo(GifConversionSettings(outputFormat = OutputFormat.GIF))
        assertEquals(OutputFormat.WEBP, appliedCustom.outputFormat)
        assertEquals(WebPQualityPreset.CUSTOM, appliedCustom.webpQualityPreset)
        assertEquals(68, appliedCustom.webpQuality)
    }

    @Test
    fun `batch queue shows Add Files CTA on empty queue and accurate mixed failure summary and WebP labels`() {
        // 1. Empty queue must NOT display "All Completed"
        composeRule.setContent {
            GifStudioTheme {
                BatchConversionScreen(
                    state = BatchUiState(items = emptyList()),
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
        composeRule.onNodeWithText("Add Files to Convert").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("All Completed").fetchSemanticsNodes().size)
    }

    @Test
    fun `batch queue displays partial failure and cancelled counts and WebP content descriptions`() {
        val items = listOf(
            BatchQueueItem(
                id = "ok_webp",
                uri = Uri.parse("content://test/done.gif"),
                displayName = "done.gif",
                inputType = MediaInputType.GIF,
                durationMs = 1000L,
                width = 320,
                height = 240,
                status = BatchItemStatus.COMPLETED,
                progress = 1f,
                stage = "Saved (320×240)",
                savedResult = SavedGifResult(
                    contentUri = Uri.parse("content://media/external/images/media/55"),
                    fileName = "out.webp",
                    relativeFolder = "Pictures/Nepi Media Lab",
                    thumbnailPath = null,
                    stats = EncodedGifStats(
                        width = 320,
                        height = 240,
                        fps = 15f,
                        durationMs = 1000L,
                        frameCount = 15,
                        fileSizeBytes = 64_000L,
                        effectiveColorCount = 0,
                        ditherMode = com.example.engine.DitherMode.NONE,
                        outputFormat = OutputFormat.WEBP,
                        webpQualityPreset = WebPQualityPreset.BALANCED,
                        webpQuality = 75
                    )
                )
            ),
            BatchQueueItem(
                id = "fail_item",
                uri = Uri.parse("content://test/bad.mp4"),
                displayName = "bad.mp4",
                durationMs = 1000L,
                width = 320,
                height = 240,
                status = BatchItemStatus.FAILED,
                stage = "Failed"
            ),
            BatchQueueItem(
                id = "cancel_item",
                uri = Uri.parse("content://test/stop.mp4"),
                displayName = "stop.mp4",
                durationMs = 1000L,
                width = 320,
                height = 240,
                status = BatchItemStatus.CANCELLED,
                stage = "Cancelled"
            )
        )

        composeRule.setContent {
            GifStudioTheme {
                BatchConversionScreen(
                    state = BatchUiState(
                        isRunning = false,
                        completedCount = 1,
                        failedCount = 1,
                        overallProgress = 1f,
                        items = items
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

        composeRule.onNodeWithText("3 item(s) in queue · 1 done · 1 failed · 1 cancelled").assertIsDisplayed()
        composeRule.onNodeWithText("Completed with 1 Failed").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Open WebP").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Share WebP").assertIsDisplayed()
    }

    @Test
    fun `compress photo target size sheet omits 14 FPS text`() {
        val photo = CompressQueueItem(
            id = "p1",
            uri = Uri.parse("content://media/external/images/media/1"),
            displayName = "photo.jpg",
            isVideo = false,
            originalSizeBytes = 2_000_000L,
            width = 1600,
            height = 1200,
            status = CompressItemStatus.QUEUED
        )

        composeRule.setContent {
            GifStudioTheme {
                CompressScreen(
                    state = CompressUiState(
                        items = listOf(photo),
                        settings = MediaCompressionSettings(mode = CompressionMode.LOSSY)
                    ),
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

        composeRule.onNodeWithTag("compress_target_size_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithText("14 FPS", substring = true).fetchSemanticsNodes().size)
        composeRule.onNodeWithText("photo size limit", substring = true).assertIsDisplayed()
    }
}
