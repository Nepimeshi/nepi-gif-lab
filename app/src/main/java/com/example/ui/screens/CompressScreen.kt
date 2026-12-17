package com.example.ui.screens

import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.CompareArrows
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch
import com.example.engine.CompressionMode
import com.example.engine.CompressionPreviewBitmaps
import com.example.engine.CompressionResolution
import com.example.engine.MediaCompressionSettings
import com.example.engine.MediaTargetSizeOptimizer
import com.example.engine.PhotoLossyFormat
import com.example.engine.StudioFormatters
import com.example.engine.TargetSizeStrategy
import com.example.engine.TargetSizeUnit
import com.example.engine.VideoCompressionCodec
import com.example.ui.components.LocalStudioHaptics
import com.example.ui.components.StudioButtonVariant
import com.example.ui.components.StudioHapticEvent
import com.example.ui.components.StudioIconButton
import com.example.ui.components.StudioPillButton
import com.example.ui.components.StudioSelectableChip
import com.example.ui.theme.AccentAmber
import com.example.ui.theme.AccentLavender
import com.example.ui.theme.AccentMint
import com.example.ui.theme.MonoSpecStyle
import com.example.viewmodel.CompressItemStatus
import com.example.viewmodel.CompressQueueItem
import com.example.viewmodel.CompressUiState
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
fun CompressScreen(
    state: CompressUiState,
    onBack: () -> Unit,
    onAddMedia: () -> Unit,
    onRemoveItem: (String) -> Unit,
    onClearQueue: () -> Unit,
    onUpdateSettings: ((MediaCompressionSettings) -> MediaCompressionSettings) -> Unit,
    onAnalyzeTargetSize: (Long) -> Unit,
    onAnalyzeTargetSizeWithStrategy: ((Long, TargetSizeStrategy) -> Unit)? = null,
    onAcceptTargetSize: () -> Unit,
    onDismissTargetSize: () -> Unit,
    onStartCompression: () -> Unit,
    onCancelCompression: () -> Unit,
    onOpenMedia: (Uri, String) -> Unit,
    onShareMedia: (Uri, String) -> Unit,
    onSelectPreviewItem: (String) -> Unit = {},
    onReplaceOriginal: (CompressQueueItem) -> Unit = {},
    onReplaceAllOriginals: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalStudioHaptics.current
    var showTargetSizeSheet by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    val activeItem = remember(state.items, state.previewItemId) {
        state.items.firstOrNull { it.id == state.previewItemId } ?: state.items.firstOrNull()
    }

    val activeEstimatedBytes = remember(activeItem, state.settings) {
        activeItem?.let { item ->
            if (item.isVideo) {
                MediaTargetSizeOptimizer.estimateVideoOutputBytes(
                    sourceWidth = item.width.takeIf { it > 0 } ?: 1280,
                    sourceHeight = item.height.takeIf { it > 0 } ?: 720,
                    sourceFps = item.fps.takeIf { it > 0f } ?: 30f,
                    durationMs = item.durationMs.takeIf { it > 0L } ?: 5000L,
                    settings = state.settings,
                    sourceSizeBytes = item.originalSizeBytes
                )
            } else {
                MediaTargetSizeOptimizer.estimatePhotoOutputBytes(
                    sourceWidth = item.width.takeIf { it > 0 } ?: 1920,
                    sourceHeight = item.height.takeIf { it > 0 } ?: 1080,
                    sourceSizeBytes = item.originalSizeBytes,
                    settings = state.settings
                )
            }
        }
    }

    val totalOriginalBytes = remember(state.items) {
        state.items.sumOf { it.originalSizeBytes.coerceAtLeast(0L) }
    }
    val totalEstimatedBytes = remember(state.items, state.settings) {
        if (state.items.isEmpty()) 0L else state.items.sumOf { item ->
            if (item.isVideo) {
                MediaTargetSizeOptimizer.estimateVideoOutputBytes(
                    sourceWidth = item.width.takeIf { it > 0 } ?: 1280,
                    sourceHeight = item.height.takeIf { it > 0 } ?: 720,
                    sourceFps = item.fps.takeIf { it > 0f } ?: 30f,
                    durationMs = item.durationMs.takeIf { it > 0L } ?: 5000L,
                    settings = state.settings,
                    sourceSizeBytes = item.originalSizeBytes
                )
            } else {
                MediaTargetSizeOptimizer.estimatePhotoOutputBytes(
                    sourceWidth = item.width.takeIf { it > 0 } ?: 1920,
                    sourceHeight = item.height.takeIf { it > 0 } ?: 1080,
                    sourceSizeBytes = item.originalSizeBytes,
                    settings = state.settings
                )
            }
        }
    }

    val showFloatingEstimate by remember(state.items.isNotEmpty(), totalEstimatedBytes) {
        derivedStateOf {
            state.items.isNotEmpty() &&
                totalEstimatedBytes > 0L &&
                (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 140)
        }
    }

    Box(
        contentAlignment = Alignment.TopCenter,
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp)
        ) {
            // Top Bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                StudioIconButton(
                    icon = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    onClick = onBack,
                    modifier = Modifier.testTag("compress_back_button")
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 8.dp)
                ) {
                    Text(
                        text = "Compress Media",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.onBackground
                    )
                    Text(
                        text = "${state.items.size} item(s) · Lossless or Lossy",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                }
                if (state.items.isNotEmpty() && !state.isRunning) {
                    StudioIconButton(
                        icon = Icons.Rounded.DeleteSweep,
                        contentDescription = "Clear Queue",
                        onClick = onClearQueue
                    )
                }
                StudioIconButton(
                    icon = Icons.Rounded.Add,
                    contentDescription = "Add Photos or Videos",
                    onClick = onAddMedia,
                    enabled = !state.isRunning,
                    modifier = Modifier.testTag("compress_add_button")
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("compress_list")
                ) {
                    if (state.items.isNotEmpty()) {
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                BeforeAfterComparisonCard(
                                    activeItem = activeItem,
                                    preview = state.previewBitmaps,
                                    originalBytes = activeItem?.originalSizeBytes ?: 0L,
                                    estimatedBytes = activeEstimatedBytes,
                                    isRendering = state.isRenderingPreview
                                )
                                if (activeItem != null) {
                                    var showProcessedAb by remember(activeItem.uri) { mutableStateOf(activeItem.savedUri != null) }
                                    var scrubAb by remember(activeItem.uri) { mutableFloatStateOf(0f) }
                                    val completedOutput = activeItem.savedUri != null && activeItem.compressedSizeBytes > 0L
                                    com.example.ui.components.SharedAbComparisonCard(
                                        showProcessed = showProcessedAb && completedOutput,
                                        onShowProcessedChange = { wantProcessed ->
                                            if (completedOutput || !wantProcessed) {
                                                showProcessedAb = wantProcessed
                                            }
                                        },
                                        scrubProgress = scrubAb,
                                        onScrubProgressChange = { scrubAb = it },
                                        stats = com.example.ui.components.AbComparisonStats(
                                            originalFps = if (activeItem.isVideo) activeItem.fps else null,
                                            processedFps = if (activeItem.isVideo && completedOutput) state.settings.resolveVideoFps(activeItem.fps) else null,
                                            originalDurationMs = if (activeItem.isVideo && activeItem.durationMs > 0L) activeItem.durationMs else null,
                                            processedDurationMs = if (activeItem.isVideo && completedOutput && activeItem.durationMs > 0L) activeItem.durationMs else null,
                                            originalSizeBytes = activeItem.originalSizeBytes,
                                            processedSizeBytes = if (completedOutput && activeItem.compressedSizeBytes > 0L) activeItem.compressedSizeBytes else null
                                        )
                                    )
                                }
                            }
                        }
                    }

                    // Compression Mode & Controls Card
                    item {
                        CompressionSettingsCard(
                            settings = state.settings,
                            videoItems = state.items.filter { it.isVideo },
                            hasPhoto = state.items.isEmpty() || state.items.any { !it.isVideo },
                            enabled = !state.isRunning,
                            onUpdateSettings = onUpdateSettings,
                            onOpenTargetSizeSheet = { showTargetSizeSheet = true }
                        )
                    }

                    if (state.items.isEmpty()) {
                        item {
                            val shape = RoundedCornerShape(20.dp)
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(shape)
                                    .background(colors.surfaceContainer)
                                    .border(1.dp, colors.outlineVariant.copy(alpha = 0.5f), shape)
                                    .padding(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Compress,
                                    contentDescription = null,
                                    tint = colors.primary,
                                    modifier = Modifier.size(36.dp)
                                )
                                Text(
                                    text = "No photos or videos selected",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.onSurface
                                )
                                Text(
                                    text = "Add photos or videos from your device, or share them from Gallery directly into Nepi Media Lab.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant
                                )
                                StudioPillButton(
                                    text = "Select Photos & Videos",
                                    icon = Icons.Rounded.Add,
                                    onClick = onAddMedia,
                                    variant = StudioButtonVariant.PRIMARY
                                )
                            }
                        }
                    } else {
                        items(state.items, key = { it.id }) { item ->
                            CompressQueueItemCard(
                                item = item,
                                isPreviewSelected = item.id == state.previewItemId,
                                canRemove = !state.isRunning,
                                onSelectPreview = { onSelectPreviewItem(item.id) },
                                onRemove = { onRemoveItem(item.id) },
                                onOpen = { uri, mime -> onOpenMedia(uri, mime) },
                                onShare = { uri, mime -> onShareMedia(uri, mime) },
                                onReplaceOriginal = { onReplaceOriginal(item) }
                            )
                        }
                    }
                }

                // Fluid floating estimated-size pill bubble that pops in when scrolling down
                androidx.compose.animation.AnimatedVisibility(
                    visible = showFloatingEstimate,
                    enter = fadeIn(tween(220)) +
                        slideInVertically(
                            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f)
                        ) { -it } +
                        scaleIn(
                            initialScale = 0.88f,
                            animationSpec = spring(dampingRatio = 0.78f, stiffness = 420f)
                        ),
                    exit = fadeOut(tween(160)) +
                        slideOutVertically(tween(160)) { -it } +
                        scaleOut(targetScale = 0.9f, animationSpec = tween(160)),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 8.dp, start = 16.dp, end = 16.dp)
                ) {
                    val estLabel = StudioFormatters.formatFileSize(totalEstimatedBytes)
                    val savingsPct = if (totalOriginalBytes > 0L) {
                        (((totalOriginalBytes - totalEstimatedBytes).toDouble() / totalOriginalBytes.toDouble()) * 100.0).roundToInt()
                    } else null
                    val pctText = savingsPct?.let { pct -> if (pct >= 0) "−$pct%" else "+${-pct}%" }
                    val accentTint = if (savingsPct != null && savingsPct < 0) AccentAmber else AccentMint

                    Surface(
                        color = colors.surfaceContainerHighest.copy(alpha = 0.96f),
                        shape = RoundedCornerShape(24.dp),
                        shadowElevation = 8.dp,
                        border = androidx.compose.foundation.BorderStroke(1.dp, accentTint.copy(alpha = 0.5f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(24.dp))
                            .clickable {
                                scope.launch { listState.animateScrollToItem(0) }
                            }
                            .testTag("floating_estimate_bubble")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Compress,
                                contentDescription = null,
                                tint = accentTint,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Est. ~$estLabel",
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = colors.onSurface
                            )
                            if (pctText != null) {
                                Surface(
                                    color = accentTint.copy(alpha = 0.16f),
                                    shape = RoundedCornerShape(10.dp)
                                ) {
                                    Text(
                                        text = pctText,
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                        color = accentTint,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = "↑",
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Bottom Action Bar
            Surface(
                color = colors.surfaceContainerLow,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    if (state.isRunning) {
                        StudioPillButton(
                            text = "Cancel Compression",
                            icon = Icons.Rounded.StopCircle,
                            variant = StudioButtonVariant.OUTLINED,
                            onClick = {
                                haptics.perform(StudioHapticEvent.PRIMARY_ACTION)
                                onCancelCompression()
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        val pendingCount = state.items.count {
                            it.status != CompressItemStatus.COMPLETED && it.status != CompressItemStatus.SKIPPED
                        }
                        val replaceableCount = state.items.count {
                            it.status == CompressItemStatus.COMPLETED && !it.originalReplaced
                        }
                        if (replaceableCount >= 2 && pendingCount == 0) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                StudioPillButton(
                                    text = "Replace All Originals ($replaceableCount)",
                                    icon = Icons.Rounded.DeleteForever,
                                    variant = StudioButtonVariant.DANGER,
                                    onClick = {
                                        haptics.perform(StudioHapticEvent.PRIMARY_ACTION)
                                        onReplaceAllOriginals()
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("replace_all_originals_button")
                                )
                                StudioPillButton(
                                    text = "Add Photos & Videos",
                                    icon = Icons.Rounded.Add,
                                    variant = StudioButtonVariant.TONAL,
                                    onClick = {
                                        haptics.perform(StudioHapticEvent.PRIMARY_ACTION)
                                        onAddMedia()
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        } else {
                            StudioPillButton(
                                text = if (pendingCount > 0) "Compress ($pendingCount)" else "Add Photos & Videos",
                                icon = if (pendingCount > 0) Icons.Rounded.Compress else Icons.Rounded.Add,
                                variant = StudioButtonVariant.PRIMARY,
                                onClick = {
                                    haptics.perform(StudioHapticEvent.PRIMARY_ACTION)
                                    if (pendingCount > 0) onStartCompression() else onAddMedia()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("compress_start_button")
                            )
                        }
                    }
                }
            }
        }
    }

    if (showTargetSizeSheet) {
        CompressTargetSizeBottomSheet(
            hasVideo = state.items.any { it.isVideo },
            recommendation = state.targetSizeRecommendation,
            onAnalyze = onAnalyzeTargetSize,
            onAnalyzeWithStrategy = onAnalyzeTargetSizeWithStrategy,
            onApply = {
                onAcceptTargetSize()
                showTargetSizeSheet = false
            },
            onDismiss = {
                onDismissTargetSize()
                showTargetSizeSheet = false
            }
        )
    }
}

@Composable
private fun CompressionSettingsCard(
    settings: MediaCompressionSettings,
    videoItems: List<CompressQueueItem>,
    hasPhoto: Boolean,
    enabled: Boolean,
    onUpdateSettings: ((MediaCompressionSettings) -> MediaCompressionSettings) -> Unit,
    onOpenTargetSizeSheet: () -> Unit
) {
    val hasVideo = videoItems.isNotEmpty()
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)

    Column(
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f), shape)
            .padding(16.dp)
    ) {
        // Lossless vs Lossy Toggle
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            CompressionMode.entries.forEach { mode ->
                val selected = settings.mode == mode
                Surface(
                    color = if (selected) colors.primaryContainer else colors.surfaceContainerHigh,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(enabled = enabled) {
                            onUpdateSettings { it.copy(mode = mode, targetSizeBytes = null) }
                        }
                        .testTag("compress_mode_${mode.name.lowercase()}")
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(vertical = 10.dp, horizontal = 8.dp)
                    ) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (mode == CompressionMode.LOSSLESS) "Zero quality loss" else "Resize, FPS & Target Size",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected) colors.onPrimaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        if (settings.mode == CompressionMode.LOSSLESS) {
            Text(
                text = when {
                    hasVideo && hasPhoto -> "Lossless mode keeps original resolution & frame rate: videos use high-efficiency visually-lossless H.265/H.264, and photos use WebP Lossless (skipping any file that cannot be made smaller)."
                    hasVideo -> "Lossless mode keeps original resolution & frame rate using high-efficiency visually-lossless H.265/H.264."
                    else -> "Lossless mode keeps original resolution using WebP Lossless (or PNG) and skips any photo that is already optimal."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        } else {
            // Auto Target Size button (like GIF Maker's Target Size)
            StudioPillButton(
                text = if (settings.targetSizeBytes != null) {
                    "Auto Target Size: ${StudioFormatters.formatFileSize(settings.targetSizeBytes)}"
                } else {
                    "Target File Size (Auto Best Settings)"
                },
                icon = Icons.Rounded.AutoFixHigh,
                variant = StudioButtonVariant.TONAL,
                enabled = enabled,
                onClick = onOpenTargetSizeSheet,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("compress_target_size_button")
            )

            // Resolution Chips (floor 240p)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Resolution (min 240p)",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurface
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    CompressionResolution.entries.forEach { res ->
                        StudioSelectableChip(
                            label = res.label,
                            selected = settings.resolution == res,
                            onClick = {
                                if (enabled) {
                                    onUpdateSettings { it.copy(resolution = res, targetSizeBytes = null) }
                                }
                            }
                        )
                    }
                }
            }

            // Video FPS Chips (only when queue has video)
            if (hasVideo) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Video Frame Rate (min 14 FPS)",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurface
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        StudioSelectableChip(
                            label = "Original",
                            selected = settings.useOriginalFps,
                            onClick = {
                                if (enabled) {
                                    onUpdateSettings { it.copy(useOriginalFps = true, targetSizeBytes = null) }
                                }
                            }
                        )
                        listOf(30f, 24f, 20f, 15f, 14f).forEach { fps ->
                            StudioSelectableChip(
                                label = "${fps.toInt()} FPS",
                                selected = !settings.useOriginalFps && settings.targetFps.roundToInt() == fps.toInt(),
                                onClick = {
                                    if (enabled) {
                                        onUpdateSettings {
                                            it.copy(useOriginalFps = false, targetFps = fps, targetSizeBytes = null)
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }

            // Quality Slider
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Compression Quality",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurface
                    )
                    Text(
                        text = "${settings.qualityPercent}%",
                        style = MonoSpecStyle,
                        color = colors.primary
                    )
                }
                Slider(
                    value = settings.qualityPercent.toFloat(),
                    onValueChange = { q ->
                        onUpdateSettings { it.copy(qualityPercent = q.roundToInt(), targetSizeBytes = null) }
                    },
                    valueRange = 15f..100f,
                    enabled = enabled
                )
            }

            // Photo Output Format (only when queue has photos)
            if (hasPhoto) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Lossy Photo Format",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurface
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PhotoLossyFormat.entries.forEach { fmt ->
                            StudioSelectableChip(
                                label = fmt.label,
                                selected = settings.photoFormat == fmt,
                                onClick = {
                                    if (enabled) onUpdateSettings { it.copy(photoFormat = fmt) }
                                }
                            )
                        }
                    }
                }
            }

            // Video Codec (H.265 / H.264) only when queue has video
            if (hasVideo) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Video Codec",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurface
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        VideoCompressionCodec.entries.forEach { codec ->
                            val selected = settings.videoCodec == codec
                            val codecSettings = remember(settings) { settings.copy(targetSizeBytes = null) }
                            val estBytes = remember(videoItems, codecSettings, codec) {
                                if (videoItems.isEmpty()) {
                                    null
                                } else {
                                    videoItems.sumOf { v ->
                                        MediaTargetSizeOptimizer.estimateVideoOutputBytes(
                                            sourceWidth = v.width.takeIf { it > 0 } ?: 1280,
                                            sourceHeight = v.height.takeIf { it > 0 } ?: 720,
                                            sourceFps = v.fps.takeIf { it > 0f } ?: 30f,
                                            durationMs = v.durationMs.takeIf { it > 0L } ?: 5000L,
                                            settings = codecSettings,
                                            codecOverride = codec
                                        )
                                    }
                                }
                            }
                            Surface(
                                color = if (selected) colors.primaryContainer else colors.surfaceContainerHigh,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .border(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) colors.primary else colors.outlineVariant.copy(alpha = 0.5f),
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .clickable(enabled = enabled) {
                                        onUpdateSettings { it.copy(videoCodec = codec) }
                                    }
                                    .testTag("video_codec_${codec.name.lowercase()}")
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = codec.label,
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                        color = if (selected) colors.onPrimaryContainer else colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (estBytes != null) {
                                        Text(
                                            text = "Est. ~${StudioFormatters.formatFileSize(estBytes)}",
                                            style = MonoSpecStyle,
                                            color = if (selected) colors.primary else colors.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Text(
                                        text = if (codec == VideoCompressionCodec.H265) "Smaller file" else "Best compatibility",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) colors.onPrimaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                com.example.ui.components.AiSmoothMotionSection(
                    enabled = settings.aiSmoothMotionEnabled,
                    mode = settings.smoothMotionMode,
                    customFps = settings.smoothMotionCustomFps,
                    onEnabledChange = { enabled ->
                        onUpdateSettings {
                            it.copy(
                                aiSmoothMotionEnabled = enabled,
                                smoothMotionMode = if (enabled && it.smoothMotionMode == com.example.engine.SmoothMotionMode.OFF) {
                                    com.example.engine.SmoothMotionMode.X2
                                } else if (!enabled) {
                                    com.example.engine.SmoothMotionMode.OFF
                                } else {
                                    it.smoothMotionMode
                                }
                            )
                        }
                    },
                    onModeChange = { mode ->
                        onUpdateSettings { it.copy(smoothMotionMode = mode) }
                    },
                    onCustomFpsChange = { fps ->
                        onUpdateSettings { it.copy(smoothMotionCustomFps = fps) }
                    }
                )
            }
        }
    }
}

@Composable
private fun BeforeAfterComparisonCard(
    activeItem: CompressQueueItem?,
    preview: CompressionPreviewBitmaps?,
    originalBytes: Long,
    estimatedBytes: Long?,
    isRendering: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    var splitFraction by remember { mutableFloatStateOf(0.5f) }
    var isVideoPlayMode by remember(activeItem?.id) { mutableStateOf(false) }
    var isVideoPlaying by remember(activeItem?.id) { mutableStateOf(true) }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceContainer)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.6f), shape)
            .padding(12.dp)
            .testTag("before_after_comparison_card")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = if (isVideoPlayMode && activeItem?.isVideo == true) "Video Preview" else "Before / After Preview",
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (activeItem?.isVideo == true) {
                Spacer(Modifier.width(8.dp))
                Surface(
                    color = colors.primaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            isVideoPlayMode = !isVideoPlayMode
                            if (isVideoPlayMode) isVideoPlaying = true
                        }
                        .testTag("preview_play_compare_toggle")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Icon(
                            imageVector = if (isVideoPlayMode) Icons.Rounded.Compare else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = colors.onPrimaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = if (isVideoPlayMode) "Compare" else "Play Video",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.onPrimaryContainer
                        )
                    }
                }
            } else {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = activeItem?.displayName.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 160.dp)
                )
            }
        }

        val beforeBmp = preview?.before
        val afterBmp = preview?.after

        if (isVideoPlayMode && activeItem?.isVideo == true) {
            val videoAspect = if (activeItem.width > 0 && activeItem.height > 0) {
                (activeItem.width.toFloat() / activeItem.height.toFloat()).coerceIn(0.65f, 2.2f)
            } else if (beforeBmp != null && !beforeBmp.isRecycled) {
                (beforeBmp.width.toFloat() / beforeBmp.height.coerceAtLeast(1).toFloat()).coerceIn(0.65f, 2.2f)
            } else {
                16f / 9f
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 140.dp, max = 250.dp)
                    .aspectRatio(videoAspect)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black)
                    .clickable { isVideoPlaying = !isVideoPlaying }
                    .testTag("compress_inline_video_player")
            ) {
                InlineCompressVideoPlayer(
                    uri = activeItem.uri,
                    isPlaying = isVideoPlaying,
                    modifier = Modifier.fillMaxSize()
                )
                if (!isVideoPlaying) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.65f))
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Play video",
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }

            Text(
                text = if (isVideoPlaying) "Playing original video · Tap video to pause" else "Paused · Tap video to resume",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        } else if (beforeBmp != null && afterBmp != null && !beforeBmp.isRecycled && !afterBmp.isRecycled) {
            val beforeImg = remember(beforeBmp) { beforeBmp.asImageBitmap() }
            val afterImg = remember(afterBmp) { afterBmp.asImageBitmap() }
            val aspect = (beforeBmp.width.toFloat() / beforeBmp.height.coerceAtLeast(1).toFloat())
                .coerceIn(0.65f, 2.2f)
            val density = LocalDensity.current

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 140.dp, max = 250.dp)
                    .aspectRatio(aspect)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.Black)
                    .pointerInput(beforeBmp, afterBmp) {
                        detectHorizontalDragGestures { change, dragAmount ->
                            change.consume()
                            val w = size.width.toFloat().coerceAtLeast(1f)
                            splitFraction = (splitFraction + dragAmount / w).coerceIn(0.05f, 0.95f)
                        }
                    }
                    .testTag("before_after_slider_surface")
            ) {
                val widthPx = with(density) { maxWidth.toPx() }
                val heightPx = with(density) { maxHeight.toPx() }
                val dividerX = (widthPx * splitFraction).coerceIn(0f, widthPx)
                val handleSize = 38.dp
                val handleRadiusPx = with(density) { (handleSize / 2).toPx() }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val dst = IntSize(size.width.roundToInt(), size.height.roundToInt())

                    // Left side: Before (Original)
                    clipRect(left = 0f, top = 0f, right = dividerX, bottom = size.height) {
                        drawImage(image = beforeImg, dstSize = dst)
                    }

                    // Right side: After (Compressed)
                    clipRect(left = dividerX, top = 0f, right = size.width, bottom = size.height) {
                        drawImage(image = afterImg, dstSize = dst)
                    }

                    // Crisp vertical split divider
                    drawLine(
                        color = Color.White,
                        start = Offset(dividerX, 0f),
                        end = Offset(dividerX, size.height),
                        strokeWidth = 2.dp.toPx()
                    )
                }

                // Corner Labels
                Surface(
                    color = Color.Black.copy(alpha = 0.68f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                ) {
                    Text(
                        text = "Before",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                Surface(
                    color = colors.primary.copy(alpha = 0.88f),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .widthIn(max = 170.dp)
                ) {
                    Text(
                        text = preview.afterLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }

                // Grabbable circular slider handle
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                x = (dividerX - handleRadiusPx).roundToInt(),
                                y = ((heightPx / 2f) - handleRadiusPx).roundToInt()
                            )
                        }
                        .size(handleSize)
                        .clip(CircleShape)
                        .background(colors.primary)
                        .border(2.dp, Color.White, CircleShape)
                        .testTag("before_after_handle")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.CompareArrows,
                        contentDescription = "Drag left or right to compare before and after",
                        tint = colors.onPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }

                if (isRendering) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.6f))
                    ) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            color = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Text(
                text = "Drag the handle left or right to compare original vs compressed.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(150.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.surfaceContainerHighest)
            ) {
                if (isRendering) {
                    CircularProgressIndicator(modifier = Modifier.size(28.dp))
                } else {
            Text(
                text = "Loading Before / After preview…",
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        }
        }

        // Live Estimated Size bar directly below preview
        if (estimatedBytes != null && estimatedBytes > 0L) {
            val estLabel = StudioFormatters.formatFileSize(estimatedBytes)
            val origLabel = if (originalBytes > 0L) StudioFormatters.formatFileSize(originalBytes) else null
            val savingsPct = if (originalBytes > 0L) {
                (((originalBytes - estimatedBytes).toDouble() / originalBytes.toDouble()) * 100.0).roundToInt()
            } else null
            val pctBadge = savingsPct?.let { pct -> if (pct >= 0) "−$pct%" else "+${-pct}%" }
            val barAccent = if (savingsPct != null && savingsPct < 0) AccentAmber else AccentMint

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceContainerHigh)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("preview_estimated_size_bar")
            ) {
                Text(
                    text = if (origLabel != null) "Was $origLabel" else "Estimated Output",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Est. ~$estLabel",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = barAccent
                )
                if (pctBadge != null) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        color = barAccent.copy(alpha = 0.16f),
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = pctBadge,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = barAccent,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InlineCompressVideoPlayer(
    uri: Uri,
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    var mediaPlayer by remember(uri) { mutableStateOf<MediaPlayer?>(null) }
    var activeSurface by remember(uri) { mutableStateOf<Surface?>(null) }
    var isPrepared by remember(uri) { mutableStateOf(false) }
    val latestIsPlaying by rememberUpdatedState(isPlaying)

    DisposableEffect(uri) {
        onDispose {
            runCatching { mediaPlayer?.release() }
            mediaPlayer = null
            runCatching { activeSurface?.release() }
            activeSurface = null
            isPrepared = false
        }
    }

    LaunchedEffect(isPrepared, isPlaying) {
        val mp = mediaPlayer ?: return@LaunchedEffect
        if (!isPrepared) return@LaunchedEffect
        runCatching {
            if (isPlaying && !mp.isPlaying) mp.start() else if (!isPlaying && mp.isPlaying) mp.pause()
        }
    }

    androidx.compose.runtime.key(uri) {
        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    isOpaque = false
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                            runCatching { mediaPlayer?.release() }
                            runCatching { activeSurface?.release() }
                            val mp = MediaPlayer()
                            val windowSurface = Surface(surface)
                            try {
                                mp.setDataSource(ctx, uri)
                                mp.setSurface(windowSurface)
                                mp.isLooping = true
                                mp.setOnErrorListener { _, _, _ ->
                                    isPrepared = false
                                    true
                                }
                                mp.setOnPreparedListener { prepared ->
                                    isPrepared = true
                                    val vw = prepared.videoWidth.toFloat().coerceAtLeast(1f)
                                    val vh = prepared.videoHeight.toFloat().coerceAtLeast(1f)
                                    val viewAspect = width.toFloat() / height.toFloat().coerceAtLeast(1f)
                                    val videoAspect = vw / vh
                                    val sx = if (videoAspect < viewAspect) videoAspect / viewAspect else 1f
                                    val sy = if (videoAspect > viewAspect) viewAspect / videoAspect else 1f
                                    setTransform(Matrix().apply {
                                        setScale(sx, sy, width / 2f, height / 2f)
                                    })
                                    if (latestIsPlaying) prepared.start()
                                }
                                mp.prepareAsync()
                                mediaPlayer = mp
                                activeSurface = windowSurface
                            } catch (_: Throwable) {
                                runCatching { mp.release() }
                                runCatching { windowSurface.release() }
                            }
                        }

                        override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

                        override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                            runCatching { mediaPlayer?.release() }
                            mediaPlayer = null
                            runCatching { activeSurface?.release() }
                            activeSurface = null
                            isPrepared = false
                            return true
                        }

                        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                    }
                }
            },
            modifier = modifier
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompressQueueItemCard(
    item: CompressQueueItem,
    isPreviewSelected: Boolean,
    canRemove: Boolean,
    onSelectPreview: () -> Unit,
    onRemove: () -> Unit,
    onOpen: (Uri, String) -> Unit,
    onShare: (Uri, String) -> Unit,
    onReplaceOriginal: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surfaceContainerLow)
            .border(
                width = if (isPreviewSelected) 1.5.dp else 1.dp,
                color = if (isPreviewSelected) colors.primary else colors.outlineVariant.copy(alpha = 0.5f),
                shape = shape
            )
            .padding(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { onSelectPreview() }
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceContainerHighest)
            ) {
                Icon(
                    imageVector = if (item.isVideo) Icons.Rounded.VideoLibrary else Icons.Rounded.Image,
                    contentDescription = null,
                    tint = colors.primary
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val dims = if (item.width > 0 && item.height > 0) "${item.width}×${item.height}" else null
                val orig = if (item.originalSizeBytes > 0L) StudioFormatters.formatFileSize(item.originalSizeBytes) else "Unknown size"
                val subtitle = buildString {
                    append(if (item.isVideo) "Video" else "Photo")
                    if (dims != null) append(" · $dims")
                    append(" · $orig")
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant
                )
            }
            if (canRemove && item.status != CompressItemStatus.PROCESSING) {
                StudioIconButton(
                    icon = Icons.Rounded.Close,
                    contentDescription = "Remove",
                    onClick = onRemove
                )
            }
        }

        if (item.status == CompressItemStatus.PROCESSING) {
            LinearProgressIndicator(
                progress = { item.progress.coerceIn(0f, 1f) },
                strokeCap = StrokeCap.Round,
                modifier = Modifier.fillMaxWidth()
            )
        } else if (item.status == CompressItemStatus.COMPLETED) {
            val origBytes = item.originalSizeBytes
            val compBytes = item.compressedSizeBytes
            val compSizeLabel = StudioFormatters.formatFileSize(compBytes)
            val origSizeLabel = if (origBytes > 0L) StudioFormatters.formatFileSize(origBytes) else "Unknown"
            val ratioLabel = if (origBytes > 0L && compBytes > 0L) {
                val ratio = origBytes.toDouble() / compBytes.toDouble()
                String.format(java.util.Locale.US, "%.2f:1", ratio)
            } else {
                "—"
            }
            val savingsPct = if (origBytes > 0L && compBytes > 0L) {
                (((origBytes - compBytes).toDouble() / origBytes.toDouble()) * 100.0).roundToInt()
            } else {
                null
            }
            val pctBadge = savingsPct?.let { pct -> if (pct >= 0) "−$pct%" else "+${-pct}%" }
            val resultAccent = if (savingsPct != null && savingsPct < 0) AccentAmber else AccentMint

            // Prominent Result Size & Ratio Card
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.surfaceContainer)
                    .border(1.dp, resultAccent.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Compressed Size",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant
                        )
                        Text(
                            text = compSizeLabel,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = resultAccent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        if (pctBadge != null) {
                            Surface(
                                color = resultAccent.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = "$pctBadge · Ratio $ratioLabel",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = resultAccent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Was $origSizeLabel",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Detailed Compressed Media Info & Settings
                val dimText = when {
                    item.width > 0 && item.height > 0 && item.compressedWidth > 0 && item.compressedHeight > 0 ->
                        "${item.width}×${item.height} → ${item.compressedWidth}×${item.compressedHeight}"
                    item.compressedWidth > 0 && item.compressedHeight > 0 ->
                        "${item.compressedWidth}×${item.compressedHeight}"
                    else -> null
                }
                if (item.appliedFormatLabel != null) {
                    Text(
                        text = buildString {
                            append(item.appliedFormatLabel)
                            if (dimText != null) append(" · $dimText")
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        color = colors.onSurface
                    )
                }
                if (item.appliedSettingsSummary != null) {
                    Text(
                        text = "Settings: ${item.appliedSettingsSummary}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                }
                if (item.savedFileName != null) {
                    Text(
                        text = "Saved as ${item.savedFileName}",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Post-Job Actions: Open, Share, Replace Original
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                val uri = item.savedUri
                val mime = item.savedMimeType
                if (uri != null && mime != null) {
                    StudioPillButton(
                        text = "Open",
                        icon = Icons.Rounded.PlayArrow,
                        variant = StudioButtonVariant.TONAL,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        onClick = { onOpen(uri, mime) }
                    )
                    StudioPillButton(
                        text = "Share",
                        icon = Icons.Rounded.Share,
                        variant = StudioButtonVariant.OUTLINED,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        onClick = { onShare(uri, mime) }
                    )
                }
                if (item.originalReplaced) {
                    Surface(
                        color = AccentMint.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = AccentMint,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Original Replaced",
                                style = MaterialTheme.typography.labelMedium,
                                color = AccentMint
                            )
                        }
                    }
                } else {
                    StudioPillButton(
                        text = "Replace Original",
                        icon = Icons.Rounded.DeleteForever,
                        variant = StudioButtonVariant.DANGER,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        onClick = onReplaceOriginal,
                        modifier = Modifier.testTag("replace_original_${item.id}")
                    )
                }
            }
        } else if (item.status == CompressItemStatus.SKIPPED) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = AccentAmber,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = item.errorMessage ?: "Skipped · Already optimal size",
                    style = MaterialTheme.typography.bodySmall,
                    color = AccentAmber
                )
            }
        } else if (item.status == CompressItemStatus.FAILED) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = colors.error,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = item.errorMessage ?: "Failed",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompressTargetSizeBottomSheet(
    hasVideo: Boolean,
    recommendation: MediaTargetSizeOptimizer.TargetSizeRecommendation?,
    onAnalyze: (Long) -> Unit,
    onAnalyzeWithStrategy: ((Long, TargetSizeStrategy) -> Unit)? = null,
    onApply: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var sliderValue by remember { mutableFloatStateOf(2f) }
    var unit by remember { mutableStateOf(TargetSizeUnit.MB) }
    var strategy by remember(hasVideo) { mutableStateOf(TargetSizeStrategy.AUTOMATIC) }

    val parsedTargetBytes = remember(sliderValue, unit) {
        (sliderValue.toDouble() * unit.bytesPerUnit).roundToLong().coerceAtLeast(1024L)
    }
    val formattedCustomLabel = remember(sliderValue, unit) {
        if (unit == TargetSizeUnit.KB) {
            "${sliderValue.roundToInt()} KB"
        } else {
            String.format(java.util.Locale.US, "%.1f MB", sliderValue)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surfaceContainerHigh
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AutoFixHigh,
                    contentDescription = null,
                    tint = AccentLavender
                )
                Text(
                    text = "Target File Size",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface
                )
            }

            Text(
                text = if (hasVideo) {
                    "Pick a preset or slide to set a custom target file size. Nepi Media Lab will choose the highest resolution (never below 240p) and frame rate (never below 14 FPS) to fit your limit."
                } else {
                    "Pick a preset or slide to set a custom target file size. Nepi Media Lab will choose the highest resolution (never below 240p) and quality to fit your photo size limit."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                listOf(
                    Triple("500 KB", 500f, TargetSizeUnit.KB),
                    Triple("1 MB", 1f, TargetSizeUnit.MB),
                    Triple("2 MB", 2f, TargetSizeUnit.MB),
                    Triple("5 MB", 5f, TargetSizeUnit.MB),
                    Triple("10 MB", 10f, TargetSizeUnit.MB)
                ).forEach { (label, num, presetUnit) ->
                    StudioSelectableChip(
                        label = label,
                        selected = unit == presetUnit && kotlin.math.abs(sliderValue - num) < 0.05f,
                        onClick = {
                            sliderValue = num
                            unit = presetUnit
                            val bytes = (num.toDouble() * presetUnit.bytesPerUnit).roundToLong()
                            onAnalyzeWithStrategy?.invoke(bytes, strategy) ?: onAnalyze(bytes)
                        }
                    )
                }
            }

            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        Text(
                            text = "Custom Size",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onSurface
                        )
                        Text(
                            text = formattedCustomLabel,
                            style = MonoSpecStyle,
                            color = colors.primary
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TargetSizeUnit.entries.forEach { u ->
                            StudioSelectableChip(
                                label = u.label,
                                selected = unit == u,
                                onClick = {
                                    if (unit != u) {
                                        sliderValue = if (u == TargetSizeUnit.KB) {
                                            ((sliderValue * 1024f) / 25f).roundToInt() * 25f
                                        } else {
                                            ((sliderValue / 1024f) * 2f).roundToInt() / 2f
                                        }.coerceIn(
                                            if (u == TargetSizeUnit.KB) 100f else 0.5f,
                                            if (u == TargetSizeUnit.KB) 1000f else 50f
                                        )
                                        unit = u
                                    }
                                }
                            )
                        }
                    }
                }

                val range = if (unit == TargetSizeUnit.KB) 100f..1000f else 0.5f..50f
                Slider(
                    value = sliderValue.coerceIn(range.start, range.endInclusive),
                    onValueChange = { raw ->
                        sliderValue = if (unit == TargetSizeUnit.KB) {
                            (raw / 25f).roundToInt() * 25f
                        } else {
                            (raw * 2f).roundToInt() / 2f
                        }
                    },
                    valueRange = range,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("compress_target_size_slider")
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Optimization Mode",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurface
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    TargetSizeStrategy.entries
                        .filter { hasVideo || it != TargetSizeStrategy.LOCK_FRAMERATE }
                        .forEach { mode ->
                            StudioSelectableChip(
                                label = mode.label,
                                selected = strategy == mode,
                                onClick = {
                                    strategy = mode
                                    onAnalyzeWithStrategy?.invoke(parsedTargetBytes, mode)
                                        ?: onAnalyze(parsedTargetBytes)
                                },
                                modifier = Modifier.testTag("compress_target_strategy_${mode.name.lowercase()}")
                            )
                        }
                }
            }

            StudioPillButton(
                text = "Calculate Best Settings",
                icon = Icons.Rounded.AutoFixHigh,
                variant = StudioButtonVariant.TONAL,
                onClick = {
                    onAnalyzeWithStrategy?.invoke(parsedTargetBytes, strategy)
                        ?: onAnalyze(parsedTargetBytes)
                },
                modifier = Modifier.fillMaxWidth()
            )

            if (recommendation != null) {
                val cardShape = RoundedCornerShape(16.dp)
                Column(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(cardShape)
                        .background(colors.surfaceContainer)
                        .border(
                            1.dp,
                            if (recommendation.hitFloorLimit) AccentAmber.copy(alpha = 0.6f) else AccentMint.copy(alpha = 0.6f),
                            cardShape
                        )
                        .padding(14.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = if (recommendation.hitFloorLimit) Icons.Rounded.WarningAmber else Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = if (recommendation.hitFloorLimit) AccentAmber else AccentMint,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (recommendation.hitFloorLimit) {
                                if (hasVideo) "Minimum Quality Floor Reached (14 FPS / 240p)"
                                else "Minimum Quality Floor Reached (240p)"
                            } else {
                                "Recommended Settings"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.onSurface
                        )
                    }
                    Text(
                        text = recommendation.summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.primary
                    )
                    Text(
                        text = "Estimated output: ~${StudioFormatters.formatFileSize(recommendation.estimatedBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant
                    )
                    Spacer(Modifier.height(4.dp))
                    StudioPillButton(
                        text = "Apply Recommended Settings",
                        icon = Icons.Rounded.CheckCircle,
                        variant = StudioButtonVariant.PRIMARY,
                        onClick = onApply,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
