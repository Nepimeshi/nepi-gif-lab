package com.example

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.test.core.app.ApplicationProvider
import com.example.engine.CompressionMode
import com.example.engine.CompressionPreviewBitmaps
import com.example.engine.CompressionResolution
import com.example.engine.IncomingShareResult
import com.example.engine.MediaCompressionSettings
import com.example.engine.MediaInputType
import com.example.engine.MediaTargetSizeOptimizer
import com.example.engine.PhotoCompressionEngine
import com.example.engine.PhotoLossyFormat
import com.example.engine.ShareIntentParser
import com.example.engine.VideoCompressionCodec
import com.example.ui.screens.CompressScreen
import com.example.ui.theme.GifStudioTheme
import com.example.viewmodel.CompressItemStatus
import com.example.viewmodel.CompressQueueItem
import com.example.viewmodel.CompressUiState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaCompressionRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `video target size optimizer never drops below 14 FPS or 240p`() {
        val extremeTinyTarget = MediaTargetSizeOptimizer.recommendForVideo(
            sourceWidth = 1920,
            sourceHeight = 1080,
            sourceFps = 60f,
            durationMs = 30_000L,
            targetBytes = 50L * 1024L // extreme 50 KB for 30s 1080p video
        )
        assertEquals(CompressionMode.LOSSY, extremeTinyTarget.settings.mode)
        assertTrue(
            "FPS must never go below 14",
            extremeTinyTarget.settings.targetFps >= 14f
        )
        val shortEdge = extremeTinyTarget.settings.resolution.shortEdgePx ?: Int.MAX_VALUE
        assertTrue(
            "Resolution short edge must never go below 240p (got $shortEdge)",
            shortEdge >= 240
        )
        assertTrue(extremeTinyTarget.hitFloorLimit)

        val generousTarget = MediaTargetSizeOptimizer.recommendForVideo(
            sourceWidth = 1920,
            sourceHeight = 1080,
            sourceFps = 30f,
            durationMs = 5_000L,
            targetBytes = 10L * 1024L * 1024L
        )
        assertEquals(CompressionResolution.ORIGINAL, generousTarget.settings.resolution)
        assertTrue(generousTarget.settings.resolveVideoFps(30f) >= 14f)
    }

    @Test
    fun `photo target size optimizer never drops below 240p`() {
        val tinyPhotoTarget = MediaTargetSizeOptimizer.recommendForPhoto(
            sourceWidth = 4000,
            sourceHeight = 3000,
            sourceSizeBytes = 5_000_000L,
            targetBytes = 8L * 1024L,
            preferredFormat = PhotoLossyFormat.JPEG
        )
        val shortEdge = tinyPhotoTarget.settings.resolution.shortEdgePx ?: Int.MAX_VALUE
        assertTrue("Photo resolution short edge must stay >= 240p", shortEdge >= 240)
        assertEquals(CompressionMode.LOSSY, tinyPhotoTarget.settings.mode)
    }

    @Test
    fun `photo compression engine compresses lossless and lossy outputs respecting 240p floor`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val srcFile = File(context.cacheDir, "test_photo_src.png")
        val bmp = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.MAGENTA)
        FileOutputStream(srcFile).use { fos ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
        bmp.recycle()

        val losslessOut = File(context.cacheDir, "test_photo_lossless.webp")
        val losslessRes = PhotoCompressionEngine.compressPhoto(
            context = context,
            uri = Uri.fromFile(srcFile),
            settings = MediaCompressionSettings(mode = CompressionMode.LOSSLESS),
            outputFile = losslessOut
        )
        assertEquals(640, losslessRes.width)
        assertEquals(480, losslessRes.height)
        assertTrue(losslessOut.exists() && losslessOut.length() > 0L)

        val lossyOut = File(context.cacheDir, "test_photo_lossy.jpg")
        val lossyRes = PhotoCompressionEngine.compressPhoto(
            context = context,
            uri = Uri.fromFile(srcFile),
            settings = MediaCompressionSettings(
                mode = CompressionMode.LOSSY,
                resolution = CompressionResolution.P240,
                qualityPercent = 75,
                photoFormat = PhotoLossyFormat.JPEG
            ),
            outputFile = lossyOut
        )
        assertTrue(minOf(lossyRes.width, lossyRes.height) >= 240)
        assertEquals("image/jpeg", lossyRes.mimeType)
        assertTrue(lossyRes.skippedAlreadyOptimal || (lossyOut.exists() && lossyOut.length() < srcFile.length()))
    }

    @Test
    fun `photo compression skips instead of saving a larger file when image is already optimal`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tinySrc = File(context.cacheDir, "already_tiny.jpg")
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.DKGRAY)
        FileOutputStream(tinySrc).use { fos ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 20, fos)
        }
        bmp.recycle()

        val out = File(context.cacheDir, "should_skip.jpg")
        val res = PhotoCompressionEngine.compressPhoto(
            context = context,
            uri = Uri.fromFile(tinySrc),
            settings = MediaCompressionSettings(
                mode = CompressionMode.LOSSY,
                qualityPercent = 98,
                photoFormat = PhotoLossyFormat.JPEG
            ),
            outputFile = out
        )
        assertTrue("Expected inflated output to be skipped", res.skippedAlreadyOptimal)
    }

    @Test
    fun `sharing static photo from gallery routes to CompressMedia`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val photoFile = File(context.cacheDir, "gallery_pic.jpg").apply {
            writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, Uri.fromFile(photoFile))
        }
        val result = ShareIntentParser.parse(context, intent)
        assertTrue("Expected CompressMedia, got $result", result is IncomingShareResult.CompressMedia)
        val media = result as IncomingShareResult.CompressMedia
        assertEquals(1, media.items.size)
        assertEquals(MediaInputType.IMAGE, media.items.first().second)
    }

    @Test
    fun `H265 target size optimizer preserves codec and delivers equal or higher resolution than H264`() {
        val h265Rec = MediaTargetSizeOptimizer.recommendForVideo(
            sourceWidth = 1920,
            sourceHeight = 1080,
            sourceFps = 30f,
            durationMs = 15_000L,
            targetBytes = 1_500_000L,
            videoCodec = VideoCompressionCodec.H265
        )
        val h264Rec = MediaTargetSizeOptimizer.recommendForVideo(
            sourceWidth = 1920,
            sourceHeight = 1080,
            sourceFps = 30f,
            durationMs = 15_000L,
            targetBytes = 1_500_000L,
            videoCodec = VideoCompressionCodec.H264
        )
        assertEquals(VideoCompressionCodec.H265, h265Rec.settings.videoCodec)
        assertTrue(h265Rec.summary.contains("H.265"))
        assertTrue(h265Rec.settings.targetFps >= 14f)
        val h265Edge = h265Rec.settings.resolution.shortEdgePx ?: Int.MAX_VALUE
        val h264Edge = h264Rec.settings.resolution.shortEdgePx ?: Int.MAX_VALUE
        assertTrue("H265 short edge ($h265Edge) should be >= H264 short edge ($h264Edge)", h265Edge >= h264Edge)
        assertTrue(h265Edge >= 240)
    }

    @Test
    fun `estimateVideoOutputBytes shows smaller estimated size for H265 than H264`() {
        val settings = MediaCompressionSettings(
            mode = CompressionMode.LOSSY,
            resolution = CompressionResolution.P720,
            useOriginalFps = false,
            targetFps = 24f,
            qualityPercent = 80
        )
        val h265Bytes = MediaTargetSizeOptimizer.estimateVideoOutputBytes(
            sourceWidth = 1920,
            sourceHeight = 1080,
            sourceFps = 30f,
            durationMs = 10_000L,
            settings = settings,
            codecOverride = VideoCompressionCodec.H265
        )
        val h264Bytes = MediaTargetSizeOptimizer.estimateVideoOutputBytes(
            sourceWidth = 1920,
            sourceHeight = 1080,
            sourceFps = 30f,
            durationMs = 10_000L,
            settings = settings,
            codecOverride = VideoCompressionCodec.H264
        )
        assertTrue("H.265 estimate ($h265Bytes) must be smaller than H.264 ($h264Bytes)", h265Bytes < h264Bytes)
    }

    @Test
    fun `compress screen displays before after slider, codec estimates, and completed result card cleanly`() {
        val beforeBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val afterBmp = Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }

        val queuedVideo = CompressQueueItem(
            id = "v1",
            uri = Uri.parse("content://media/external/video/media/1"),
            displayName = "vacation_clip_4k.mp4",
            isVideo = true,
            originalSizeBytes = 10_000_000L,
            width = 1920,
            height = 1080,
            durationMs = 12_000L,
            fps = 30f,
            status = CompressItemStatus.COMPLETED,
            progress = 1f,
            compressedSizeBytes = 2_500_000L,
            savedUri = Uri.parse("content://media/external/video/media/99"),
            savedFileName = "NepiMediaLab_vacation_clip.mp4",
            savedMimeType = "video/mp4",
            compressedWidth = 1280,
            compressedHeight = 720,
            appliedFormatLabel = "H.265 (HEVC) · MP4",
            appliedSettingsSummary = "720p · 24 FPS · 80% quality"
        )

        val state = CompressUiState(
            items = listOf(queuedVideo),
            settings = MediaCompressionSettings(
                mode = CompressionMode.LOSSY,
                resolution = CompressionResolution.P720,
                useOriginalFps = false,
                targetFps = 24f,
                qualityPercent = 80,
                videoCodec = VideoCompressionCodec.H265
            ),
            previewItemId = "v1",
            previewBitmaps = CompressionPreviewBitmaps(
                itemId = "v1",
                before = beforeBmp,
                after = afterBmp,
                afterLabel = "After · 720p · 80%"
            )
        )

        composeRule.setContent {
            GifStudioTheme {
                CompressScreen(
                    state = state,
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

        composeRule.onNodeWithTag("before_after_comparison_card").assertIsDisplayed()
        composeRule.onNodeWithTag("before_after_handle").assertIsDisplayed()
        composeRule.onNodeWithTag("preview_estimated_size_bar").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("compress_list").performScrollToIndex(1)
        composeRule.onNodeWithTag("video_codec_h265").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("video_codec_h264").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("compress_list").performScrollToIndex(2)
        composeRule.onNodeWithTag("floating_estimate_bubble").assertIsDisplayed()
        composeRule.onNodeWithText("Compressed Size").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Replace Original").performScrollTo().assertIsDisplayed()
    }
}
