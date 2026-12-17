package com.example.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.example.data.BatchQueueEntity
import com.example.data.BatchQueueRepository
import com.example.data.ConversionHistoryEntity
import com.example.data.ConversionPresetEntity
import com.example.data.GifSettingsCodec
import com.example.data.GifStudioDatabase
import com.example.data.HistoryRepository
import com.example.data.PresetRepository
import com.example.data.UserPreferencesRepository
import android.media.MediaMetadataRetriever
import android.provider.OpenableColumns
import com.example.engine.AspectRatioPreset
import com.example.engine.BatchEstimateManager
import com.example.engine.BatchEstimateRequest
import com.example.engine.BatchItemEstimateState
import com.example.engine.BatchTotalSizeEstimate
import com.example.engine.ColorQualityPreset
import com.example.engine.CompressionMode
import com.example.engine.CompressionPreviewBitmaps
import com.example.engine.CompressionPreviewRenderer
import com.example.engine.ConversionProgress
import com.example.engine.DitherMode
import com.example.engine.EncodedGifStats
import com.example.engine.GalleryExporter
import com.example.engine.GifConversionSettings
import com.example.engine.GifGeometryCalculator
import com.example.engine.GifSizeEstimator
import com.example.engine.LiveGifPreviewData
import com.example.engine.LiveGifPreviewRenderer
import com.example.engine.MediaCompressionSettings
import com.example.engine.MediaFrameSourceOpener
import com.example.engine.MediaInputType
import com.example.engine.MediaSizeEstimator
import com.example.engine.MediaTargetSizeOptimizer
import com.example.engine.NormalizedCropRect
import com.example.engine.OutputFormat
import com.example.engine.PhotoCompressionEngine
import com.example.engine.ResolutionPreset
import com.example.engine.SavedGifResult
import com.example.engine.SeamlessLoopDetector
import com.example.engine.SeamlessLoopResult
import com.example.engine.SeamlessLoopStatus
import com.example.engine.ShareIntentParser
import com.example.engine.SizeEstimate
import com.example.engine.TargetFileSizeOptimizer
import com.example.engine.TargetSizeRecommendation
import com.example.engine.VideoCompressionEngine
import com.example.engine.VideoFrameSource
import com.example.engine.VideoMetadata
import com.example.engine.WebPQualityPreset
import com.example.ui.theme.ThemeMode
import com.example.worker.BatchConversionWorker
import com.example.worker.GifConversionWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class PreviewMode {
    ORIGINAL,
    GIF_PREVIEW
}

enum class EditorTab {
    TRIM_CROP,
    SIZE_MOTION,
    COLOR_DITHER
}

data class SeamlessLoopUiState(
    val enabled: Boolean = false,
    val isSearching: Boolean = false,
    val result: SeamlessLoopResult? = null,
    val referenceThumbnail: Bitmap? = null,
    val candidateThumbnail: Bitmap? = null
)

data class EditorUiState(
    val isLoadingVideo: Boolean = false,
    val errorMessage: String? = null,
    val metadata: VideoMetadata? = null,
    val settings: GifConversionSettings = GifConversionSettings.DEFAULT,
    val seamlessLoop: SeamlessLoopUiState = SeamlessLoopUiState(),
    val filmstrip: List<Bitmap> = emptyList(),
    val isLoadingFilmstrip: Boolean = false,
    val currentPositionMs: Long = 0L,
    val isPlaying: Boolean = true,
    val previewMode: PreviewMode = PreviewMode.ORIGINAL,
    val activeTab: EditorTab = EditorTab.TRIM_CROP,
    val isCropOverlayVisible: Boolean = true,
    val isEstimatingSize: Boolean = false,
    val sizeEstimate: SizeEstimate? = null,
    val isRenderingGifPreview: Boolean = false,
    val liveGifPreview: LiveGifPreviewData? = null,
    val gifPreviewError: String? = null,
    val isAnalyzingTargetSize: Boolean = false,
    val targetSizeRecommendation: TargetSizeRecommendation? = null,
    val targetSizeError: String? = null
)

sealed interface ExportUiState {
    data object Idle : ExportUiState
    data class Converting(
        val progress: ConversionProgress,
        val workId: UUID
    ) : ExportUiState
    data class Success(
        val result: SavedGifResult,
        val estimatedBytes: Long?
    ) : ExportUiState
    data class Error(val message: String) : ExportUiState
    data object Cancelled : ExportUiState
}

enum class BatchItemStatus {
    QUEUED,
    PROCESSING,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class BatchQueueItem(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    val displayName: String,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val inputType: MediaInputType = MediaInputType.VIDEO,
    val thumbnail: Bitmap? = null,
    val status: BatchItemStatus = BatchItemStatus.QUEUED,
    val progress: Float = 0f,
    val isIndeterminate: Boolean = false,
    val stage: String = "Queued",
    val savedResult: SavedGifResult? = null,
    val errorMessage: String? = null,
    val customSettings: GifConversionSettings? = null,
    val estimateState: BatchItemEstimateState = BatchItemEstimateState.Idle
)

data class BatchUiState(
    val items: List<BatchQueueItem> = emptyList(),
    val sharedSettings: GifConversionSettings = GifConversionSettings.DEFAULT,
    val isPreparingQueue: Boolean = false,
    val isRunning: Boolean = false,
    val isCancelled: Boolean = false,
    val overallProgress: Float = 0f,
    val completedCount: Int = 0,
    val failedCount: Int = 0,
    val totalSizeEstimate: BatchTotalSizeEstimate = BatchTotalSizeEstimate()
)

enum class CompressItemStatus {
    QUEUED,
    PROCESSING,
    COMPLETED,
    SKIPPED,
    FAILED,
    CANCELLED
}

data class CompressQueueItem(
    val id: String = UUID.randomUUID().toString(),
    val uri: Uri,
    val displayName: String,
    val isVideo: Boolean,
    val originalSizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0L,
    val fps: Float = 30f,
    val status: CompressItemStatus = CompressItemStatus.QUEUED,
    val progress: Float = 0f,
    val compressedSizeBytes: Long = 0L,
    val savedUri: Uri? = null,
    val savedFileName: String? = null,
    val savedMimeType: String? = null,
    val compressedWidth: Int = 0,
    val compressedHeight: Int = 0,
    val appliedFormatLabel: String? = null,
    val appliedSettingsSummary: String? = null,
    val originalReplaced: Boolean = false,
    val errorMessage: String? = null
)

data class CompressUiState(
    val items: List<CompressQueueItem> = emptyList(),
    val settings: MediaCompressionSettings = MediaCompressionSettings(),
    val isPreparingQueue: Boolean = false,
    val isRunning: Boolean = false,
    val targetSizeRecommendation: MediaTargetSizeOptimizer.TargetSizeRecommendation? = null,
    val previewItemId: String? = null,
    val previewBitmaps: CompressionPreviewBitmaps? = null,
    val isRenderingPreview: Boolean = false
)

fun computeBatchTotalEstimate(items: List<BatchQueueItem>): BatchTotalSizeEstimate {
    var totalEstBytes = 0L
    var readyCount = 0
    var estimatableCount = 0
    var estimatingCount = 0
    var unavailableCount = 0
    var actualCompletedBytes = 0L
    var completedCount = 0

    for (item in items) {
        if (item.status == BatchItemStatus.COMPLETED) {
            completedCount++
            actualCompletedBytes += item.savedResult?.stats?.fileSizeBytes?.coerceAtLeast(0L) ?: 0L
            continue
        }
        estimatableCount++
        when (val est = item.estimateState) {
            is BatchItemEstimateState.Ready -> {
                if (est.estimate.estimatedBytes > 0L) {
                    totalEstBytes += est.estimate.estimatedBytes
                    readyCount++
                } else {
                    unavailableCount++
                }
            }
            BatchItemEstimateState.Estimating,
            BatchItemEstimateState.Idle -> estimatingCount++
            is BatchItemEstimateState.Unavailable -> unavailableCount++
        }
    }

    return BatchTotalSizeEstimate(
        totalEstimatedBytes = totalEstBytes,
        readyItemCount = readyCount,
        totalEstimatableCount = estimatableCount,
        estimatingCount = estimatingCount,
        unavailableCount = unavailableCount,
        actualCompletedBytes = actualCompletedBytes,
        completedCount = completedCount
    )
}

class GifStudioViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val preferencesRepo = UserPreferencesRepository(appContext)
    private val database = GifStudioDatabase.getInstance(appContext)
    private val historyRepo = HistoryRepository(database.historyDao())
    private val presetRepo = PresetRepository(database.presetDao())
    private val batchQueueRepo = BatchQueueRepository(database.batchQueueDao())
    private val workManager = WorkManager.getInstance(appContext)

    val themeMode: StateFlow<ThemeMode> = preferencesRepo.themeModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ThemeMode.DARK)

    val hapticsPreference: StateFlow<Boolean?> = preferencesRepo.hapticsPreferenceFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val allHistory: StateFlow<List<ConversionHistoryEntity>> = historyRepo.allHistory
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentHistory: StateFlow<List<ConversionHistoryEntity>> = historyRepo.recentHistory(6)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val presets: StateFlow<List<ConversionPresetEntity>> = presetRepo.allPresets
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _editorState = MutableStateFlow(EditorUiState())
    val editorState: StateFlow<EditorUiState> = _editorState.asStateFlow()

    private val _exportState = MutableStateFlow<ExportUiState>(ExportUiState.Idle)
    val exportState: StateFlow<ExportUiState> = _exportState.asStateFlow()

    private val _batchState = MutableStateFlow(BatchUiState())
    val batchState: StateFlow<BatchUiState> = _batchState.asStateFlow()

    private val _compressState = MutableStateFlow(CompressUiState())
    val compressState: StateFlow<CompressUiState> = _compressState.asStateFlow()

    private var compressJob: Job? = null
    private var compressPreviewJob: Job? = null
    private var retiredCompressPreview: CompressionPreviewBitmaps? = null

    private val batchThumbCache = java.util.concurrent.ConcurrentHashMap<String, Bitmap>()

    private val batchEstimateManager = BatchEstimateManager(
        scope = viewModelScope,
        sourceOpener = { uri -> MediaFrameSourceOpener.open(appContext, uri) },
        context = appContext
    )

    @Volatile
    private var activeFrameSource: VideoFrameSource? = null
    private var loadVideoJob: Job? = null
    private var estimateJob: Job? = null
    private var livePreviewJob: Job? = null
    private var targetSizeJob: Job? = null
    private var seamlessLoopJob: Job? = null
    private var exportObserverJob: Job? = null
    private var previewViewportBucketPx: Int = LiveGifPreviewRenderer.DEFAULT_PREVIEW_LONG_EDGE

    init {
        viewModelScope.launch {
            presetRepo.ensureBuiltInPresets()
            val saved = preferencesRepo.savedSettingsFlow.first()
            _editorState.update { it.copy(settings = saved) }
            _batchState.update { it.copy(sharedSettings = saved) }
            syncBatchEstimates()
        }
        recoverActiveSingleExport()
        observePersistedBatchQueue()
        observeBatchEstimateUpdates()
        observeBatchWorkerState()
    }

    private fun recoverActiveSingleExport() {
        viewModelScope.launch {
            workManager.getWorkInfosByTagFlow(GifConversionWorker.TAG_SINGLE_EXPORT).collect { infos ->
                val active = infos.firstOrNull {
                    it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
                }
                if (active != null && _exportState.value is ExportUiState.Idle) {
                    observeSingleExportWork(active.id, estimatedBytes = null)
                }
            }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            preferencesRepo.setThemeMode(mode)
        }
    }

    fun setHapticsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferencesRepo.setHapticsEnabled(enabled)
        }
    }

    suspend fun decodeOriginalFrame(timeUs: Long, maxEdgePx: Int): Bitmap? {
        val source = activeFrameSource ?: return null
        return withContext(Dispatchers.Default) {
            try {
                if (source is com.example.engine.AnimatedGifFrameSource || source is com.example.engine.AnimatedWebPFrameSource) {
                    val nativeBmp = source.getFrameAtTimeUs(timeUs, null) ?: return@withContext null
                    val maxDim = maxOf(nativeBmp.width, nativeBmp.height)
                    if (maxEdgePx > 0 && maxDim > maxEdgePx) {
                        val scale = maxEdgePx.toDouble() / maxDim.toDouble()
                        val dstW = (nativeBmp.width * scale).toInt().coerceAtLeast(2)
                        val dstH = (nativeBmp.height * scale).toInt().coerceAtLeast(2)
                        try {
                            com.example.engine.FrameTransformer.scaleBitmapHighQuality(nativeBmp, dstW, dstH)
                        } finally {
                            if (!nativeBmp.isRecycled) nativeBmp.recycle()
                        }
                    } else {
                        nativeBmp
                    }
                } else {
                    source.getFrameAtTimeUs(timeUs, maxEdgePx)
                }
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun onPreviewViewportSizeChanged(maxEdgePx: Int) {
        if (maxEdgePx <= 0) return
        val bucket = when {
            maxEdgePx <= 480 -> 480
            maxEdgePx <= 640 -> 640
            maxEdgePx <= 720 -> 720
            else -> LiveGifPreviewRenderer.MAX_PREVIEW_LONG_EDGE
        }
        val previous = previewViewportBucketPx
        previewViewportBucketPx = bucket
        // If viewport grew into a sharper bucket while Live Preview is open, re-render crisply
        if (bucket > previous && _editorState.value.previewMode == PreviewMode.GIF_PREVIEW) {
            scheduleLiveGifPreview(debounceMs = 80L)
        }
    }

    private fun scheduleDeferredBitmapCleanup(recycleBlock: () -> Unit) {
        viewModelScope.launch {
            delay(360L)
            recycleBlock()
        }
    }

    fun loadVideoForEditor(uri: Uri) {
        loadVideoJob?.cancel()
        estimateJob?.cancel()
        livePreviewJob?.cancel()
        targetSizeJob?.cancel()
        seamlessLoopJob?.cancel()

        val stalePreview = _editorState.value.liveGifPreview
        val staleFilmstrip = _editorState.value.filmstrip
        val staleSource = activeFrameSource
        activeFrameSource = null

        _editorState.update {
            EditorUiState(
                isLoadingVideo = true,
                settings = it.settings
            )
        }

        scheduleDeferredBitmapCleanup {
            stalePreview?.recycleAll()
            staleFilmstrip.forEach { if (!it.isRecycled) it.recycle() }
        }
        if (staleSource != null) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { staleSource.close() }
            }
        }

        loadVideoJob = viewModelScope.launch {
            try {
                val savedSettings = preferencesRepo.savedSettingsFlow.first()
                val source = withContext(Dispatchers.IO) {
                    MediaFrameSourceOpener.open(appContext, uri)
                }
                activeFrameSource = source
                val meta = source.metadata

                val initialSettings = savedSettings.copy(
                    outputFormat = if (meta.isWebPInput) OutputFormat.GIF else savedSettings.outputFormat,
                    useOriginalFps = true,
                    trimStartMs = 0L,
                    trimEndMs = meta.durationMs,
                    cropRect = NormalizedCropRect.FULL,
                    aspectRatioPreset = AspectRatioPreset.ORIGINAL,
                    rotationDegrees = 0,
                    loopCount = meta.loopCount,
                    seamlessLoopEnabled = false,
                    seamlessLoopStartPtsUs = null,
                    seamlessLoopEndPtsUs = null,
                    seamlessLoopEndMs = null,
                    seamlessLoopResolved = false
                )

                _editorState.update {
                    it.copy(
                        isLoadingVideo = false,
                        isLoadingFilmstrip = true,
                        errorMessage = null,
                        metadata = meta,
                        settings = initialSettings,
                        currentPositionMs = 0L,
                        isPlaying = true,
                        previewMode = PreviewMode.ORIGINAL
                    )
                }

                // Kick off filmstrip extraction + initial size estimate in parallel
                launch {
                    try {
                        val strip = LiveGifPreviewRenderer.extractFilmstrip(source, count = 10, thumbMaxEdge = 144)
                        _editorState.update { it.copy(filmstrip = strip, isLoadingFilmstrip = false) }
                    } catch (_: Throwable) {
                        _editorState.update { it.copy(isLoadingFilmstrip = false) }
                    }
                }
                scheduleSizeEstimate(debounceMs = 80L)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _editorState.update {
                    it.copy(
                        isLoadingVideo = false,
                        errorMessage = t.message ?: "Failed to load selected file."
                    )
                }
            }
        }
    }

    fun updateEditorSettings(transform: (GifConversionSettings) -> GifConversionSettings) {
        val prev = _editorState.value.settings
        val meta = _editorState.value.metadata
        val transformed = transform(prev).sanitized().let { s ->
            if (meta != null) {
                val start = s.trimStartMs.coerceIn(0L, (meta.durationMs - 50L).coerceAtLeast(0L))
                val end = (if (s.trimEndMs <= start) meta.durationMs else s.trimEndMs)
                    .coerceIn((start + 50L).coerceAtMost(meta.durationMs), meta.durationMs)
                s.copy(trimStartMs = start, trimEndMs = end)
            } else s
        }

        val justEnabledLoop = !prev.seamlessLoopEnabled && transformed.seamlessLoopEnabled
        val justDisabledLoop = prev.seamlessLoopEnabled && !transformed.seamlessLoopEnabled
        val loopAffectingChanged = transformed.seamlessLoopEnabled && (
            justEnabledLoop ||
                transformed.trimStartMs != prev.trimStartMs ||
                transformed.trimEndMs != prev.trimEndMs ||
                transformed.cropRect != prev.cropRect ||
                transformed.rotationDegrees != prev.rotationDegrees ||
                transformed.useOriginalFps != prev.useOriginalFps ||
                transformed.fps != prev.fps ||
                transformed.speed != prev.speed
            )

        val updated = when {
            justDisabledLoop -> transformed.copy(
                seamlessLoopStartPtsUs = null,
                seamlessLoopEndPtsUs = null,
                seamlessLoopEndMs = null,
                seamlessLoopResolved = false
            )
            loopAffectingChanged -> transformed.copy(
                seamlessLoopStartPtsUs = null,
                seamlessLoopEndPtsUs = null,
                seamlessLoopEndMs = null,
                seamlessLoopResolved = false
            )
            else -> transformed
        }

        if (justDisabledLoop) {
            seamlessLoopJob?.cancel()
        }

        val stalePreviewToRecycle = if (_editorState.value.previewMode != PreviewMode.GIF_PREVIEW) {
            _editorState.value.liveGifPreview
        } else {
            null
        }

        _editorState.update { state ->
            val maxPlayEnd = updated.effectiveTrimEndMs.coerceAtLeast(updated.trimStartMs)
            val clampedPos = state.currentPositionMs.coerceIn(updated.trimStartMs, maxPlayEnd)
            val nextLoopState = when {
                !updated.seamlessLoopEnabled -> SeamlessLoopUiState(enabled = false)
                loopAffectingChanged -> SeamlessLoopUiState(
                    enabled = true,
                    isSearching = true,
                    result = null
                )
                else -> state.seamlessLoop
            }
            state.copy(
                settings = updated,
                seamlessLoop = nextLoopState,
                currentPositionMs = clampedPos,
                liveGifPreview = if (state.previewMode == PreviewMode.GIF_PREVIEW) state.liveGifPreview else null
            )
        }
        if (stalePreviewToRecycle != null) {
            scheduleDeferredBitmapCleanup { stalePreviewToRecycle.recycleAll() }
        }

        // Persist non-clip-specific preferences
        viewModelScope.launch {
            preferencesRepo.saveLastUsedSettings(updated)
        }

        if (loopAffectingChanged) {
            scheduleSeamlessLoopDetection(debounceMs = if (justEnabledLoop) 40L else 280L)
        }

        scheduleSizeEstimate()
        if (_editorState.value.previewMode == PreviewMode.GIF_PREVIEW) {
            scheduleLiveGifPreview()
        }
    }

    fun toggleSeamlessLoop(enabled: Boolean) {
        updateEditorSettings { it.copy(seamlessLoopEnabled = enabled) }
    }

    fun cancelSeamlessLoopSearch() {
        seamlessLoopJob?.cancel()
        _editorState.update { state ->
            val s = state.settings
            val reqStart = s.trimStartMs
            val reqEnd = s.trimEndMs
            val cancelledResult = SeamlessLoopResult(
                status = SeamlessLoopStatus.INTERRUPTED,
                requestedStartMs = reqStart,
                requestedMinEndMs = reqEnd,
                message = "Search stopped; keeping manual endpoint (${com.example.engine.StudioFormatters.formatTimestamp(reqEnd)})."
            )
            state.copy(
                settings = s.copy(
                    seamlessLoopStartPtsUs = null,
                    seamlessLoopEndPtsUs = null,
                    seamlessLoopEndMs = null,
                    seamlessLoopResolved = true
                ),
                seamlessLoop = SeamlessLoopUiState(
                    enabled = true,
                    isSearching = false,
                    result = cancelledResult
                )
            )
        }
    }

    fun retrySeamlessLoopSearch() {
        if (!_editorState.value.settings.seamlessLoopEnabled) {
            toggleSeamlessLoop(true)
        } else {
            scheduleSeamlessLoopDetection(debounceMs = 0L)
        }
    }

    fun useBestLoopCandidate() {
        val state = _editorState.value
        val res = state.seamlessLoop.result ?: return
        val bestPtsUs = res.bestCandidatePtsUs ?: return
        val bestEndMs = res.bestCandidateEndMs ?: return
        val updatedSettings = state.settings.copy(
            seamlessLoopStartPtsUs = res.authoritativeStartPtsUs ?: state.settings.seamlessLoopStartPtsUs,
            seamlessLoopEndPtsUs = bestPtsUs,
            seamlessLoopEndMs = bestEndMs,
            seamlessLoopResolved = true
        )
        val extMs = (bestEndMs - updatedSettings.trimEndMs).coerceAtLeast(0L)
        val updatedResult = res.copy(
            detectedLoopStartNextCyclePtsUs = bestPtsUs,
            detectedEndMs = bestEndMs,
            extensionMs = extMs
        )
        _editorState.update {
            it.copy(
                settings = updatedSettings,
                seamlessLoop = it.seamlessLoop.copy(result = updatedResult),
                currentPositionMs = bestEndMs.coerceIn(updatedSettings.trimStartMs, bestEndMs)
            )
        }
        scheduleSizeEstimate(debounceMs = 40L)
        if (_editorState.value.previewMode == PreviewMode.GIF_PREVIEW) {
            scheduleLiveGifPreview(debounceMs = 40L)
        }
    }

    private fun scheduleSeamlessLoopDetection(debounceMs: Long = 260L) {
        val source = activeFrameSource ?: return
        seamlessLoopJob?.cancel()
        _editorState.update {
            it.copy(
                seamlessLoop = SeamlessLoopUiState(
                    enabled = true,
                    isSearching = true,
                    result = null
                )
            )
        }
        seamlessLoopJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val snapshotSettings = _editorState.value.settings
            if (!snapshotSettings.seamlessLoopEnabled) return@launch

            val result = try {
                SeamlessLoopDetector.detect(
                    frameSource = source,
                    settings = snapshotSettings
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                SeamlessLoopResult(
                    status = SeamlessLoopStatus.FAILED,
                    requestedStartMs = snapshotSettings.trimStartMs,
                    requestedMinEndMs = snapshotSettings.trimEndMs,
                    message = t.message?.takeIf { it.isNotBlank() } ?: "Seamless loop detection failed."
                )
            }

            if (!_editorState.value.settings.seamlessLoopEnabled) return@launch

            val refPtsUs = result.authoritativeStartPtsUs ?: (snapshotSettings.trimStartMs * 1000L)
            val candPtsUs = result.detectedLoopStartNextCyclePtsUs ?: result.bestCandidatePtsUs
            val refThumb = decodeLoopComparisonThumb(source, snapshotSettings, refPtsUs)
            val candThumb = candPtsUs?.let { decodeLoopComparisonThumb(source, snapshotSettings, it) }

            val prevRefThumb = _editorState.value.seamlessLoop.referenceThumbnail
            val prevCandThumb = _editorState.value.seamlessLoop.candidateThumbnail

            _editorState.update { state ->
                val cur = state.settings
                val updatedSettings = if (result.status == SeamlessLoopStatus.FOUND &&
                    result.detectedLoopStartNextCyclePtsUs != null
                ) {
                    cur.copy(
                        seamlessLoopStartPtsUs = result.authoritativeStartPtsUs,
                        seamlessLoopEndPtsUs = result.detectedLoopStartNextCyclePtsUs,
                        seamlessLoopEndMs = result.detectedEndMs,
                        seamlessLoopResolved = true
                    )
                } else {
                    cur.copy(
                        seamlessLoopStartPtsUs = result.authoritativeStartPtsUs,
                        seamlessLoopEndPtsUs = null,
                        seamlessLoopEndMs = null,
                        seamlessLoopResolved = true
                    )
                }
                val maxPlayEnd = updatedSettings.effectiveTrimEndMs.coerceAtLeast(updatedSettings.trimStartMs)
                state.copy(
                    settings = updatedSettings,
                    seamlessLoop = SeamlessLoopUiState(
                        enabled = true,
                        isSearching = false,
                        result = result,
                        referenceThumbnail = refThumb,
                        candidateThumbnail = candThumb
                    ),
                    currentPositionMs = state.currentPositionMs.coerceIn(updatedSettings.trimStartMs, maxPlayEnd)
                )
            }
            scheduleDeferredBitmapCleanup {
                if (prevRefThumb != null && !prevRefThumb.isRecycled) prevRefThumb.recycle()
                if (prevCandThumb != null && !prevCandThumb.isRecycled) prevCandThumb.recycle()
            }

            scheduleSizeEstimate(debounceMs = 40L)
            if (_editorState.value.previewMode == PreviewMode.GIF_PREVIEW) {
                scheduleLiveGifPreview(debounceMs = 40L)
            }
        }
    }

    private suspend fun decodeLoopComparisonThumb(
        source: VideoFrameSource,
        settings: GifConversionSettings,
        ptsUs: Long
    ): Bitmap? = withContext(Dispatchers.Default) {
        try {
            val outDims = GifGeometryCalculator.calculateOutputDimensions(
                orientedSourceWidth = source.metadata.orientedWidth,
                orientedSourceHeight = source.metadata.orientedHeight,
                settings = settings
            )
            val maxEdge = maxOf(outDims.width, outDims.height).coerceAtLeast(2)
            val scale = if (maxEdge > 160) 160.0 / maxEdge.toDouble() else 1.0
            val tw = (outDims.width * scale).toInt().coerceAtLeast(16)
            val th = (outDims.height * scale).toInt().coerceAtLeast(16)
            val raw = source.getFrameAtTimeUs(ptsUs, 320) ?: return@withContext null
            try {
                com.example.engine.FrameTransformer.transformFrame(
                    source = raw,
                    extraRotationDegrees = settings.rotationDegrees,
                    cropRect = settings.cropRect,
                    targetWidth = tw,
                    targetHeight = th,
                    highQualityDownscale = true
                )
            } finally {
                if (!raw.isRecycled) raw.recycle()
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun setPreviewMode(mode: PreviewMode) {
        _editorState.update { it.copy(previewMode = mode) }
        if (mode == PreviewMode.GIF_PREVIEW) {
            scheduleLiveGifPreview(debounceMs = 60L)
        } else {
            livePreviewJob?.cancel()
        }
    }

    fun setActiveEditorTab(tab: EditorTab) {
        _editorState.update { it.copy(activeTab = tab) }
    }

    fun toggleCropOverlay() {
        _editorState.update { it.copy(isCropOverlayVisible = !it.isCropOverlayVisible) }
    }

    fun setPlaybackPosition(ms: Long) {
        val state = _editorState.value
        val maxEnd = state.settings.effectiveTrimEndMs.takeIf { it > 0L } ?: state.metadata?.durationMs ?: 0L
        val clamped = ms.coerceIn(state.settings.trimStartMs, maxEnd.coerceAtLeast(state.settings.trimStartMs))
        _editorState.update { it.copy(currentPositionMs = clamped) }
    }

    fun togglePlayPause() {
        _editorState.update { it.copy(isPlaying = !it.isPlaying) }
    }

    fun setPlaying(playing: Boolean) {
        _editorState.update { it.copy(isPlaying = playing) }
    }

    fun stepFrame(direction: Int) {
        val state = _editorState.value
        val meta = state.metadata ?: return
        val trimStart = state.settings.trimStartMs
        val trimEnd = state.settings.effectiveTrimEndMs.coerceAtLeast(trimStart)
        val nextPos = if ((meta.isGifInput || meta.isWebPInput) && meta.frameTimestampsUs.isNotEmpty()) {
            val curUs = state.currentPositionMs * 1000L
            val curIdx = meta.frameTimestampsUs.indexOfLast { it <= curUs }.coerceAtLeast(0)
            val targetIdx = (curIdx + direction).coerceIn(0, meta.frameTimestampsUs.lastIndex)
            (meta.frameTimestampsUs[targetIdx] / 1000L).coerceIn(trimStart, trimEnd)
        } else {
            val frameStepMs = (1000f / meta.frameRate.coerceIn(5f, 60f)).toLong().coerceAtLeast(33L)
            (state.currentPositionMs + direction * frameStepMs).coerceIn(trimStart, trimEnd)
        }
        _editorState.update { it.copy(isPlaying = false, currentPositionMs = nextPos) }
    }

    fun applyAspectRatioPreset(preset: AspectRatioPreset) {
        val meta = _editorState.value.metadata ?: return
        if (preset == AspectRatioPreset.FREE) {
            _editorState.update { it.copy(isCropOverlayVisible = true) }
            updateEditorSettings { it.copy(aspectRatioPreset = preset) }
            return
        }
        val rotated = GifGeometryCalculator.rotatedDimensions(
            meta.orientedWidth,
            meta.orientedHeight,
            _editorState.value.settings.rotationDegrees
        )
        val rect = NormalizedCropRect.centeredForAspectRatio(
            sourceWidth = rotated.width,
            sourceHeight = rotated.height,
            targetRatio = preset.ratio
        )
        _editorState.update { it.copy(isCropOverlayVisible = true) }
        updateEditorSettings { it.copy(aspectRatioPreset = preset, cropRect = rect) }
    }

    fun rotate90Degrees() {
        updateEditorSettings {
            val nextRot = (it.rotationDegrees + 90) % 360
            it.copy(
                rotationDegrees = nextRot,
                cropRect = NormalizedCropRect.FULL,
                aspectRatioPreset = AspectRatioPreset.ORIGINAL
            )
        }
    }

    fun resetSettingsToDefaults() {
        seamlessLoopJob?.cancel()
        val meta = _editorState.value.metadata
        viewModelScope.launch {
            preferencesRepo.resetConversionSettingsToDefault()
        }
        val reset = GifConversionSettings.DEFAULT.copy(
            trimStartMs = 0L,
            trimEndMs = meta?.durationMs ?: 0L
        )
        val stalePreview = if (_editorState.value.previewMode != PreviewMode.GIF_PREVIEW) {
            _editorState.value.liveGifPreview
        } else {
            null
        }
        _editorState.update { state ->
            state.copy(
                settings = reset,
                seamlessLoop = SeamlessLoopUiState(),
                liveGifPreview = if (state.previewMode == PreviewMode.GIF_PREVIEW) state.liveGifPreview else null
            )
        }
        if (stalePreview != null) {
            scheduleDeferredBitmapCleanup { stalePreview.recycleAll() }
        }
        _batchState.update { it.copy(sharedSettings = GifConversionSettings.DEFAULT) }
        syncBatchEstimates()
        if (meta != null) {
            scheduleSizeEstimate(debounceMs = 60L)
            if (_editorState.value.previewMode == PreviewMode.GIF_PREVIEW) {
                scheduleLiveGifPreview(debounceMs = 60L)
            }
        }
    }

    // --- Saved Conversion Presets ---

    fun saveCurrentEditorSettingsAsPreset(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val settings = _editorState.value.settings
        viewModelScope.launch(Dispatchers.IO) {
            presetRepo.saveCustomPreset(trimmed, settings)
        }
    }

    fun saveBatchSettingsAsPreset(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        val settings = _batchState.value.sharedSettings
        viewModelScope.launch(Dispatchers.IO) {
            presetRepo.saveCustomPreset(trimmed, settings)
        }
    }

    fun applyPresetToEditor(preset: ConversionPresetEntity) {
        updateEditorSettings { current -> preset.applyTo(current) }
    }

    fun applyPresetToBatch(preset: ConversionPresetEntity) {
        updateBatchSharedSettings { current -> preset.applyTo(current) }
    }

    fun renamePreset(id: Long, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            presetRepo.renameCustomPreset(id, trimmed)
        }
    }

    fun deletePreset(id: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            presetRepo.deleteCustomPreset(id)
        }
    }

    // --- Target File Size Recommendations ---

    fun analyzeTargetFileSize(
        targetBytes: Long,
        strategy: com.example.engine.TargetSizeStrategy = com.example.engine.TargetSizeStrategy.AUTOMATIC
    ) {
        val source = activeFrameSource ?: return
        targetSizeJob?.cancel()
        val currentSettings = _editorState.value.settings
        _editorState.update {
            it.copy(
                isAnalyzingTargetSize = true,
                targetSizeRecommendation = null,
                targetSizeError = null
            )
        }
        targetSizeJob = viewModelScope.launch {
            try {
                val recommendation = TargetFileSizeOptimizer.analyze(
                    frameSource = source,
                    currentSettings = currentSettings,
                    targetBytes = targetBytes,
                    context = appContext,
                    strategy = strategy
                )
                _editorState.update {
                    it.copy(
                        isAnalyzingTargetSize = false,
                        targetSizeRecommendation = recommendation,
                        targetSizeError = null
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _editorState.update {
                    it.copy(
                        isAnalyzingTargetSize = false,
                        targetSizeError = t.message ?: "Unable to analyze target file size."
                    )
                }
            }
        }
    }

    fun acceptTargetSizeRecommendation() {
        val rec = _editorState.value.targetSizeRecommendation ?: return
        _editorState.update {
            it.copy(
                targetSizeRecommendation = null,
                targetSizeError = null
            )
        }
        updateEditorSettings { rec.recommendedSettings }
    }

    fun dismissTargetSizeRecommendation() {
        targetSizeJob?.cancel()
        _editorState.update {
            it.copy(
                isAnalyzingTargetSize = false,
                targetSizeRecommendation = null,
                targetSizeError = null
            )
        }
    }

    private fun scheduleSizeEstimate(debounceMs: Long = 260L) {
        val source = activeFrameSource ?: return
        estimateJob?.cancel()
        _editorState.update { it.copy(isEstimatingSize = true) }
        estimateJob = viewModelScope.launch {
            delay(debounceMs)
            val currentSettings = _editorState.value.settings
            try {
                val estimate = MediaSizeEstimator.estimate(appContext, source, currentSettings)
                _editorState.update {
                    it.copy(isEstimatingSize = false, sizeEstimate = estimate)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _editorState.update { it.copy(isEstimatingSize = false) }
            }
        }
    }

    fun retryLiveGifPreview() {
        scheduleLiveGifPreview(debounceMs = 0L)
    }

    private fun scheduleLiveGifPreview(debounceMs: Long = 320L) {
        val source = activeFrameSource ?: return
        livePreviewJob?.cancel()
        _editorState.update {
            it.copy(
                isRenderingGifPreview = true,
                gifPreviewError = null
            )
        }
        livePreviewJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val currentSettings = _editorState.value.settings
            try {
                val preview = LiveGifPreviewRenderer.renderPreview(
                    frameSource = source,
                    settings = currentSettings,
                    context = appContext,
                    targetMaxEdgePx = previewViewportBucketPx
                )
                val previous = _editorState.value.liveGifPreview
                _editorState.update {
                    it.copy(
                        isRenderingGifPreview = false,
                        gifPreviewError = null,
                        liveGifPreview = preview
                    )
                }
                if (previous != null && previous !== preview) {
                    viewModelScope.launch {
                        delay(360L)
                        previous.recycleAll()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val formatName = if (currentSettings.outputFormat == OutputFormat.WEBP) "WebP" else "GIF"
                _editorState.update {
                    it.copy(
                        isRenderingGifPreview = false,
                        gifPreviewError = t.message?.takeIf { msg -> msg.isNotBlank() }
                            ?: "Unable to render $formatName preview."
                    )
                }
            }
        }
    }

    // --- Single Video Export via WorkManager ---

    fun startSingleExport() {
        val state = _editorState.value
        val meta = state.metadata ?: return
        val estimatedBytes = state.sizeEstimate?.estimatedBytes

        val request = OneTimeWorkRequestBuilder<GifConversionWorker>()
            .setInputData(
                GifConversionWorker.buildInputData(
                    videoUri = meta.uri,
                    settings = state.settings,
                    sourceName = meta.displayName
                )
            )
            .addTag(GifConversionWorker.TAG_SINGLE_EXPORT)
            .build()

        workManager.enqueue(request)
        _exportState.value = ExportUiState.Converting(
            progress = ConversionProgress(
                percent = 0f,
                currentFrame = 0,
                totalFrames = 0,
                stage = "Preparing media frames…",
                isIndeterminate = true
            ),
            workId = request.id
        )

        observeSingleExportWork(request.id, estimatedBytes)
    }

    private fun observeSingleExportWork(workId: UUID, estimatedBytes: Long?) {
        exportObserverJob?.cancel()
        exportObserverJob = viewModelScope.launch {
            workManager.getWorkInfoByIdFlow(workId).collect { workInfo ->
                if (workInfo == null) return@collect
                val fallbackSettings = _editorState.value.settings
                when (workInfo.state) {
                    WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING -> {
                        val rawPct = workInfo.progress.getFloat(GifConversionWorker.KEY_PROGRESS_PERCENT, 0f)
                        val pct = rawPct.coerceIn(0f, 0.99f)
                        val isIndeterminate = workInfo.progress.getBoolean(
                            GifConversionWorker.KEY_PROGRESS_INDETERMINATE,
                            rawPct <= 0f
                        )
                        val stage = workInfo.progress.getString(GifConversionWorker.KEY_PROGRESS_STAGE)
                            ?: "Preparing media frames…"
                        val cur = workInfo.progress.getInt(GifConversionWorker.KEY_CURRENT_FRAME, 0)
                        val total = workInfo.progress.getInt(GifConversionWorker.KEY_TOTAL_FRAMES, 0)
                        _exportState.value = ExportUiState.Converting(
                            progress = ConversionProgress(
                                percent = pct,
                                currentFrame = cur,
                                totalFrames = total,
                                stage = stage,
                                isIndeterminate = isIndeterminate
                            ),
                            workId = workId
                        )
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        val out = workInfo.outputData
                        val uriStr = out.getString(GifConversionWorker.KEY_OUT_URI).orEmpty()
                        val dither = DitherMode.entries.firstOrNull {
                            it.name == out.getString(GifConversionWorker.KEY_OUT_DITHER)
                        } ?: fallbackSettings.ditherMode
                        val outFormat = OutputFormat.entries.firstOrNull {
                            it.name == out.getString(GifConversionWorker.KEY_OUT_FORMAT)
                        } ?: fallbackSettings.outputFormat
                        val webpPreset = WebPQualityPreset.entries.firstOrNull {
                            it.name == out.getString(GifConversionWorker.KEY_OUT_WEBP_QUALITY_PRESET)
                        }
                        val rawWebpQuality = out.getInt(GifConversionWorker.KEY_OUT_WEBP_QUALITY, -1)
                        val stats = EncodedGifStats(
                            width = out.getInt(GifConversionWorker.KEY_OUT_WIDTH, 0),
                            height = out.getInt(GifConversionWorker.KEY_OUT_HEIGHT, 0),
                            fps = out.getFloat(GifConversionWorker.KEY_OUT_FPS, fallbackSettings.fps),
                            durationMs = out.getLong(GifConversionWorker.KEY_OUT_DURATION_MS, 0L),
                            frameCount = out.getInt(GifConversionWorker.KEY_OUT_FRAME_COUNT, 0),
                            fileSizeBytes = out.getLong(GifConversionWorker.KEY_OUT_FILE_SIZE, 0L),
                            effectiveColorCount = out.getInt(GifConversionWorker.KEY_OUT_COLOR_COUNT, 128),
                            ditherMode = dither,
                            outputFormat = outFormat,
                            webpQualityPreset = if (outFormat == OutputFormat.WEBP) {
                                webpPreset ?: fallbackSettings.webpQualityPreset
                            } else {
                                null
                            },
                            webpQuality = if (outFormat == OutputFormat.WEBP) {
                                rawWebpQuality.takeIf { it >= 0 } ?: fallbackSettings.resolvedWebpQuality
                            } else {
                                null
                            },
                            hasTransparency = out.getBoolean(GifConversionWorker.KEY_OUT_HAS_TRANSPARENCY, false)
                        )
                        val defaultName = if (outFormat == OutputFormat.WEBP) "output.webp" else "output.gif"
                        val result = SavedGifResult(
                            contentUri = Uri.parse(uriStr),
                            fileName = out.getString(GifConversionWorker.KEY_OUT_FILE_NAME) ?: defaultName,
                            relativeFolder = out.getString(GifConversionWorker.KEY_OUT_FOLDER)
                                ?: GalleryExporter.GALLERY_FOLDER_DISPLAY,
                            thumbnailPath = out.getString(GifConversionWorker.KEY_OUT_THUMB_PATH)?.takeIf { it.isNotBlank() },
                            stats = stats
                        )
                        _exportState.value = ExportUiState.Success(result, estimatedBytes)
                    }
                    WorkInfo.State.FAILED -> {
                        val err = workInfo.outputData.getString(GifConversionWorker.KEY_ERROR)
                            ?: "Conversion failed. Please try again with different settings."
                        _exportState.value = ExportUiState.Error(err)
                    }
                    WorkInfo.State.CANCELLED -> {
                        _exportState.value = ExportUiState.Cancelled
                    }
                    WorkInfo.State.BLOCKED -> Unit
                }
            }
        }
    }

    fun cancelSingleExport() {
        val current = _exportState.value
        if (current is ExportUiState.Converting) {
            workManager.cancelWorkById(current.workId)
        }
    }

    fun resetExportState() {
        exportObserverJob?.cancel()
        _exportState.value = ExportUiState.Idle
    }

    // --- Persistent Background Batch Conversion Queue ---

    private fun observePersistedBatchQueue() {
        viewModelScope.launch {
            batchQueueRepo.allItems.collect { entities ->
                val activeIds = entities.map { it.id }.toSet()
                // Evict stale cache references cleanly without synchronous recycle() during draw
                val staleKeys = batchThumbCache.keys.filter { it !in activeIds }
                staleKeys.forEach { key ->
                    batchThumbCache.remove(key)
                }

                val estimateMap = batchEstimateManager.estimates.value
                val uiItems = withContext(Dispatchers.IO) {
                    entities.map { entity ->
                        entity.toUiItem(
                            estimateState = estimateMap[entity.id] ?: BatchItemEstimateState.Idle
                        )
                    }
                }

                val total = uiItems.size
                val completed = uiItems.count { it.status == BatchItemStatus.COMPLETED }
                val failed = uiItems.count { it.status == BatchItemStatus.FAILED }
                val cancelled = uiItems.count { it.status == BatchItemStatus.CANCELLED }
                val activeFraction = uiItems
                    .filter { it.status == BatchItemStatus.PROCESSING }
                    .sumOf { it.progress.toDouble() }
                val overall = if (total == 0) {
                    0f
                } else {
                    ((completed + failed + cancelled + activeFraction) / total.toDouble())
                        .toFloat()
                        .coerceIn(0f, 1f)
                }

                _batchState.update { state ->
                    state.copy(
                        items = uiItems,
                        completedCount = completed,
                        failedCount = failed,
                        overallProgress = overall,
                        totalSizeEstimate = computeBatchTotalEstimate(uiItems)
                    )
                }

                syncBatchEstimates(uiItems, _batchState.value.sharedSettings)
            }
        }
    }

    private fun observeBatchEstimateUpdates() {
        viewModelScope.launch {
            batchEstimateManager.estimates.collect { estimateMap ->
                _batchState.update { state ->
                    if (state.items.isEmpty()) {
                        state.copy(totalSizeEstimate = BatchTotalSizeEstimate())
                    } else {
                        val updatedItems = state.items.map { item ->
                            val nextEstimate = estimateMap[item.id] ?: BatchItemEstimateState.Idle
                            if (item.estimateState == nextEstimate) item else item.copy(estimateState = nextEstimate)
                        }
                        state.copy(
                            items = updatedItems,
                            totalSizeEstimate = computeBatchTotalEstimate(updatedItems)
                        )
                    }
                }
            }
        }
    }

    private fun syncBatchEstimates(
        items: List<BatchQueueItem> = _batchState.value.items,
        sharedSettings: GifConversionSettings = _batchState.value.sharedSettings
    ) {
        if (items.isEmpty()) {
            batchEstimateManager.clearQueueState(clearCache = false)
            return
        }
        val requests = items.map { item ->
            BatchEstimateRequest(
                id = item.id,
                uri = item.uri,
                durationMs = item.durationMs,
                isCompleted = item.status == BatchItemStatus.COMPLETED,
                isReadable = item.durationMs > 0L && item.width > 0 && item.height > 0,
                customSettings = item.customSettings
            )
        }
        batchEstimateManager.syncQueue(requests, sharedSettings)
    }

    private fun observeBatchWorkerState() {
        viewModelScope.launch {
            workManager.getWorkInfosForUniqueWorkFlow(BatchConversionWorker.UNIQUE_WORK_NAME)
                .collect { infos ->
                    val running = infos.any {
                        it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
                    }
                    _batchState.update { it.copy(isRunning = running) }
                }
        }
    }

    private fun BatchQueueEntity.toUiItem(
        estimateState: BatchItemEstimateState = BatchItemEstimateState.Idle
    ): BatchQueueItem {
        val statusEnum = BatchItemStatus.entries.firstOrNull { it.name == status } ?: BatchItemStatus.QUEUED
        val typeEnum = MediaInputType.entries.firstOrNull { it.name == inputType } ?: MediaInputType.VIDEO
        val cachedThumb = batchThumbCache[id] ?: thumbnailPath?.let { path ->
            runCatching {
                val file = File(path)
                if (file.exists()) BitmapFactory.decodeFile(path)?.also { batchThumbCache[id] = it } else null
            }.getOrNull()
        }

        val saved = if (statusEnum == BatchItemStatus.COMPLETED && !savedUri.isNullOrBlank()) {
            val savedFmt = OutputFormat.entries.firstOrNull { it.name == savedOutputFormat }
                ?: if (savedFileName?.endsWith(".webp", ignoreCase = true) == true) OutputFormat.WEBP else OutputFormat.GIF
            val dither = DitherMode.entries.firstOrNull { it.name == savedDitherMode } ?: DitherMode.FLOYD_STEINBERG
            val webpPreset = WebPQualityPreset.entries.firstOrNull { it.name == savedDitherMode }
            SavedGifResult(
                contentUri = Uri.parse(savedUri),
                fileName = savedFileName ?: if (savedFmt == OutputFormat.WEBP) "batch.webp" else "batch.gif",
                relativeFolder = GalleryExporter.GALLERY_FOLDER_DISPLAY,
                thumbnailPath = savedThumbnailPath,
                stats = EncodedGifStats(
                    width = savedWidth,
                    height = savedHeight,
                    fps = savedFps,
                    durationMs = savedDurationMs,
                    frameCount = savedFrameCount,
                    fileSizeBytes = savedFileSizeBytes,
                    effectiveColorCount = savedColorCount,
                    ditherMode = dither,
                    outputFormat = savedFmt,
                    webpQualityPreset = if (savedFmt == OutputFormat.WEBP) webpPreset else null,
                    webpQuality = if (savedFmt == OutputFormat.WEBP) webpPreset?.defaultQuality else null
                )
            )
        } else {
            null
        }

        return BatchQueueItem(
            id = id,
            uri = Uri.parse(uri),
            displayName = displayName,
            durationMs = durationMs,
            width = width,
            height = height,
            inputType = typeEnum,
            thumbnail = cachedThumb,
            status = statusEnum,
            progress = progress,
            isIndeterminate = isIndeterminate,
            stage = stage,
            savedResult = saved,
            errorMessage = errorMessage,
            customSettings = GifSettingsCodec.decode(customSettingsEncoded),
            estimateState = estimateState
        )
    }

    fun addBatchVideos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _batchState.update { it.copy(isPreparingQueue = true, isCancelled = false) }
        viewModelScope.launch {
            try {
                val pendingThumbs = ArrayList<Pair<String, Bitmap>>(uris.size)
                val entities = withContext(Dispatchers.IO) {
                    val thumbDir = File(appContext.cacheDir, "batch_thumbs").apply { mkdirs() }
                    uris.map { uri ->
                        val itemId = UUID.randomUUID().toString()
                        try {
                            MediaFrameSourceOpener.open(appContext, uri).use { src ->
                                val thumb = src.getFrameAtTimeUs(0L, 180)
                                val thumbPath = thumb?.let { bmp ->
                                    val thumbFile = File(thumbDir, "$itemId.jpg")
                                    val savedPath = runCatching {
                                        thumbFile.outputStream().use { out ->
                                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                                        }
                                        thumbFile.absolutePath
                                    }.getOrNull()
                                    pendingThumbs.add(itemId to bmp)
                                    savedPath
                                }
                                BatchQueueEntity(
                                    id = itemId,
                                    sortOrder = 0,
                                    uri = uri.toString(),
                                    displayName = src.metadata.displayName,
                                    durationMs = src.metadata.durationMs,
                                    width = src.metadata.orientedWidth,
                                    height = src.metadata.orientedHeight,
                                    inputType = src.metadata.inputType.name,
                                    thumbnailPath = thumbPath,
                                    status = BatchItemStatus.QUEUED.name,
                                    stage = "Queued"
                                )
                            }
                        } catch (_: Throwable) {
                            BatchQueueEntity(
                                id = itemId,
                                sortOrder = 0,
                                uri = uri.toString(),
                                displayName = uri.lastPathSegment ?: "Unsupported file",
                                durationMs = 0L,
                                width = 0,
                                height = 0,
                                inputType = MediaInputType.VIDEO.name,
                                status = BatchItemStatus.FAILED.name,
                                stage = "Unsupported or corrupted file",
                                errorMessage = "Could not read media metadata."
                            )
                        }
                    }
                }
                withContext(Dispatchers.IO) {
                    batchQueueRepo.appendItems(entities)
                }
                pendingThumbs.forEach { (id, bmp) ->
                    batchThumbCache[id] = bmp
                }
            } finally {
                _batchState.update { it.copy(isPreparingQueue = false) }
            }
        }
    }

    fun moveBatchItemUp(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            batchQueueRepo.moveItem(itemId, -1)
        }
    }

    fun moveBatchItemDown(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            batchQueueRepo.moveItem(itemId, +1)
        }
    }

    fun removeBatchItem(itemId: String) {
        val target = _batchState.value.items.firstOrNull { it.id == itemId } ?: return
        if (target.status == BatchItemStatus.PROCESSING) return
        viewModelScope.launch(Dispatchers.IO) {
            batchQueueRepo.removeItem(itemId)
            runCatching { File(appContext.cacheDir, "batch_thumbs/$itemId.jpg").delete() }
        }
    }

    fun removeCompletedBatchItems() {
        viewModelScope.launch(Dispatchers.IO) {
            val completedIds = batchQueueRepo.getAll()
                .filter { it.status == BatchItemStatus.COMPLETED.name }
                .map { it.id }
            batchQueueRepo.removeCompleted()
            completedIds.forEach { id ->
                runCatching { File(appContext.cacheDir, "batch_thumbs/$id.jpg").delete() }
            }
        }
    }

    fun clearBatchQueue() {
        if (_batchState.value.isRunning) return
        batchEstimateManager.clearQueueState(clearCache = false)
        viewModelScope.launch(Dispatchers.IO) {
            batchQueueRepo.clearAll()
            runCatching { File(appContext.cacheDir, "batch_thumbs").deleteRecursively() }
        }
        _batchState.update {
            it.copy(
                overallProgress = 0f,
                completedCount = 0,
                failedCount = 0,
                isCancelled = false,
                totalSizeEstimate = BatchTotalSizeEstimate()
            )
        }
    }

    fun updateBatchSharedSettings(transform: (GifConversionSettings) -> GifConversionSettings) {
        val updated = transform(_batchState.value.sharedSettings).sanitized()
        _batchState.update { it.copy(sharedSettings = updated) }
        syncBatchEstimates(sharedSettings = updated)
        viewModelScope.launch {
            preferencesRepo.saveLastUsedSettings(updated)
        }
    }

    fun setBatchItemCustomSettings(itemId: String, settings: GifConversionSettings?) {
        viewModelScope.launch(Dispatchers.IO) {
            batchQueueRepo.setCustomSettings(itemId, settings?.sanitized())
        }
    }

    fun retryBatchItem(itemId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                batchQueueRepo.requeueItem(itemId)
            }
            if (!_batchState.value.isRunning) {
                enqueueBatchWorker()
            }
        }
    }

    fun cancelActiveBatchItem(itemId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            batchQueueRepo.requestCancelItem(itemId)
        }
    }

    fun startBatchConversion() {
        val currentState = _batchState.value
        if (currentState.isRunning || currentState.items.isEmpty()) return

        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                batchQueueRepo.resetFailedAndCancelledToQueued()
            }
            _batchState.update { it.copy(isCancelled = false) }
            enqueueBatchWorker()
        }
    }

    private fun enqueueBatchWorker() {
        val shared = _batchState.value.sharedSettings
        val request = OneTimeWorkRequestBuilder<BatchConversionWorker>()
            .setInputData(BatchConversionWorker.buildInputData(shared))
            .addTag(GifConversionWorker.TAG_BATCH_WORK)
            .build()

        workManager.enqueueUniqueWork(
            BatchConversionWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun cancelBatchConversion() {
        _batchState.update { it.copy(isCancelled = true) }
        workManager.cancelUniqueWork(BatchConversionWorker.UNIQUE_WORK_NAME)
        workManager.cancelAllWorkByTag(GifConversionWorker.TAG_BATCH_WORK)
        viewModelScope.launch(Dispatchers.IO) {
            batchQueueRepo.markPendingAndActiveCancelled()
        }
    }

    // --- Compression Actions (Photo & Video Lossless/Lossy) ---

    fun addCompressItems(uris: List<Uri>) {
        if (uris.isEmpty()) return
        addTypedCompressItems(uris.map { it to null })
    }

    fun addTypedCompressItems(itemsWithTypes: List<Pair<Uri, MediaInputType?>>) {
        if (itemsWithTypes.isEmpty()) return
        viewModelScope.launch {
            _compressState.update { it.copy(isPreparingQueue = true) }
            val prepared = withContext(Dispatchers.IO) {
                itemsWithTypes.mapNotNull { (uri, knownType) ->
                    runCatching { buildCompressQueueItem(uri, knownType) }.getOrNull()
                }
            }
            _compressState.update { current ->
                val existingUris = current.items.map { it.uri.toString() }.toSet()
                val uniqueNew = prepared.filter { it.uri.toString() !in existingUris }
                val updatedItems = current.items + uniqueNew
                val activePreviewId = current.previewItemId?.takeIf { id -> updatedItems.any { it.id == id } }
                    ?: updatedItems.firstOrNull()?.id
                current.copy(
                    items = updatedItems,
                    isPreparingQueue = false,
                    previewItemId = activePreviewId
                )
            }
            scheduleCompressPreview(debounceMs = 40L)
        }
    }

    private fun buildCompressQueueItem(uri: Uri, knownType: MediaInputType?): CompressQueueItem {
        val detectedType = knownType ?: ShareIntentParser.detectSupportedMediaType(appContext, uri)
        val isVideo = detectedType == MediaInputType.VIDEO
        val originalSize = PhotoCompressionEngine.queryUriSizeBytes(appContext, uri)
        var displayName = uri.lastPathSegment?.substringAfterLast('/') ?: if (isVideo) "video.mp4" else "photo.jpg"
        runCatching {
            appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) {
                    c.getString(idx)?.takeIf { it.isNotBlank() }?.let { displayName = it }
                }
            }
        }

        var w = 0
        var h = 0
        var durationMs = 0L
        var fps = 30f

        if (isVideo) {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(appContext, uri)
                val rawW = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val rawH = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                w = if (rot == 90 || rot == 270) rawH else rawW
                h = if (rot == 90 || rot == 270) rawW else rawH
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val capturedFps = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
                if (capturedFps != null && capturedFps > 1f) fps = capturedFps
            } catch (_: Throwable) {
            } finally {
                runCatching { retriever.release() }
            }
        } else {
            runCatching {
                appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeStream(stream, null, opts)
                    w = opts.outWidth.coerceAtLeast(0)
                    h = opts.outHeight.coerceAtLeast(0)
                }
            }
        }

        return CompressQueueItem(
            uri = uri,
            displayName = displayName,
            isVideo = isVideo,
            originalSizeBytes = originalSize,
            width = w,
            height = h,
            durationMs = durationMs,
            fps = fps
        )
    }

    fun removeCompressItem(id: String) {
        _compressState.update { state ->
            val remaining = state.items.filterNot { it.id == id }
            val nextPreviewId = if (state.previewItemId == id) remaining.firstOrNull()?.id else state.previewItemId
            state.copy(items = remaining, previewItemId = nextPreviewId)
        }
        scheduleCompressPreview(debounceMs = 40L)
    }

    fun clearCompressQueue() {
        cancelCompression()
        compressPreviewJob?.cancel()
        val stalePreview = _compressState.value.previewBitmaps
        _compressState.update {
            it.copy(
                items = emptyList(),
                targetSizeRecommendation = null,
                previewItemId = null,
                previewBitmaps = null,
                isRenderingPreview = false
            )
        }
        val staleRetired = retiredCompressPreview
        retiredCompressPreview = null
        scheduleDeferredBitmapCleanup {
            stalePreview?.recycleAll()
            staleRetired?.recycleAll()
        }
    }

    fun selectCompressPreviewItem(id: String) {
        if (_compressState.value.previewItemId == id) return
        _compressState.update { it.copy(previewItemId = id) }
        scheduleCompressPreview(debounceMs = 20L)
    }

    fun updateCompressSettings(transform: (MediaCompressionSettings) -> MediaCompressionSettings) {
        _compressState.update { state ->
            state.copy(
                settings = transform(state.settings).sanitized(),
                targetSizeRecommendation = null,
                items = state.items.map { item ->
                    if (item.status == CompressItemStatus.SKIPPED) {
                        item.copy(status = CompressItemStatus.QUEUED, errorMessage = null)
                    } else item
                }
            )
        }
        scheduleCompressPreview(debounceMs = 160L)
    }

    fun analyzeCompressTargetSize(
        targetBytes: Long,
        strategy: com.example.engine.TargetSizeStrategy = com.example.engine.TargetSizeStrategy.AUTOMATIC
    ) {
        val state = _compressState.value
        val items = state.items
        val sampleVideo = items.firstOrNull { it.isVideo }
        val samplePhoto = items.firstOrNull { !it.isVideo }

        val rec = when {
            sampleVideo != null -> MediaTargetSizeOptimizer.recommendForVideo(
                sourceWidth = sampleVideo.width.takeIf { it > 0 } ?: 1280,
                sourceHeight = sampleVideo.height.takeIf { it > 0 } ?: 720,
                sourceFps = sampleVideo.fps.takeIf { it > 0f } ?: 30f,
                durationMs = sampleVideo.durationMs.takeIf { it > 0L } ?: 5000L,
                targetBytes = targetBytes,
                preferredPhotoFormat = state.settings.photoFormat,
                videoCodec = state.settings.videoCodec,
                strategy = strategy
            )
            samplePhoto != null -> MediaTargetSizeOptimizer.recommendForPhoto(
                sourceWidth = samplePhoto.width.takeIf { it > 0 } ?: 1920,
                sourceHeight = samplePhoto.height.takeIf { it > 0 } ?: 1080,
                sourceSizeBytes = samplePhoto.originalSizeBytes,
                targetBytes = targetBytes,
                preferredFormat = state.settings.photoFormat,
                strategy = strategy
            )
            else -> MediaTargetSizeOptimizer.recommendForVideo(
                sourceWidth = 1280,
                sourceHeight = 720,
                sourceFps = 30f,
                durationMs = 5000L,
                targetBytes = targetBytes,
                preferredPhotoFormat = state.settings.photoFormat,
                videoCodec = state.settings.videoCodec,
                strategy = strategy
            )
        }
        _compressState.update { it.copy(targetSizeRecommendation = rec) }
    }

    fun acceptCompressTargetSize() {
        val rec = _compressState.value.targetSizeRecommendation ?: return
        _compressState.update { state ->
            state.copy(
                settings = rec.settings.sanitized(),
                targetSizeRecommendation = null,
                items = state.items.map { item ->
                    if (item.status == CompressItemStatus.SKIPPED) {
                        item.copy(status = CompressItemStatus.QUEUED, progress = 0f, errorMessage = null)
                    } else {
                        item
                    }
                }
            )
        }
        scheduleCompressPreview(debounceMs = 40L)
    }

    private fun scheduleCompressPreview(debounceMs: Long = 160L) {
        compressPreviewJob?.cancel()
        val state = _compressState.value
        val targetItem = state.items.firstOrNull { it.id == state.previewItemId }
            ?: state.items.firstOrNull()
        if (targetItem == null) {
            _compressState.update { it.copy(previewBitmaps = null, isRenderingPreview = false) }
            return
        }
        val settingsSnapshot = state.settings.sanitized()
        compressPreviewJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            _compressState.update { it.copy(isRenderingPreview = true) }
            val rendered = runCatching {
                CompressionPreviewRenderer.renderPreview(
                    context = appContext,
                    itemId = targetItem.id,
                    uri = targetItem.uri,
                    isVideo = targetItem.isVideo,
                    sourceWidth = targetItem.width,
                    sourceHeight = targetItem.height,
                    durationMs = targetItem.durationMs,
                    settings = settingsSnapshot
                )
            }.getOrNull()

            var previousToRetire: CompressionPreviewBitmaps? = null
            _compressState.update { current ->
                previousToRetire = current.previewBitmaps
                current.copy(
                    previewItemId = targetItem.id,
                    previewBitmaps = rendered ?: current.previewBitmaps,
                    isRenderingPreview = false
                )
            }
            if (previousToRetire != null && previousToRetire !== rendered) {
                retiredCompressPreview?.recycleAll()
                retiredCompressPreview = previousToRetire
            }
        }
    }

    fun dismissCompressTargetSize() {
        _compressState.update { it.copy(targetSizeRecommendation = null) }
    }

    fun startCompression() {
        val current = _compressState.value
        if (current.isRunning || current.items.isEmpty()) return

        compressJob?.cancel()
        compressJob = viewModelScope.launch {
            _compressState.update { state ->
                state.copy(
                    isRunning = true,
                    items = state.items.map { item ->
                        if (item.status == CompressItemStatus.FAILED ||
                            item.status == CompressItemStatus.CANCELLED ||
                            item.status == CompressItemStatus.SKIPPED
                        ) {
                            item.copy(status = CompressItemStatus.QUEUED, progress = 0f, errorMessage = null)
                        } else item
                    }
                )
            }

            try {
                val snapshotItems = _compressState.value.items.filter {
                    it.status != CompressItemStatus.COMPLETED && it.status != CompressItemStatus.SKIPPED
                }
                val settings = _compressState.value.settings.sanitized()
                val photoItems = snapshotItems.filter { !it.isVideo }
                val videoItems = snapshotItems.filter { it.isVideo }

                // Process photos in parallel (up to 3 workers) for fast batch throughput
                if (photoItems.isNotEmpty()) {
                    val photoSemaphore = Semaphore(permits = 3)
                    coroutineScope {
                        for (item in photoItems) {
                            launch {
                                photoSemaphore.withPermit {
                                    compressSingleItem(item, settings)
                                }
                            }
                        }
                    }
                }

                // Process videos sequentially to respect single hardware MediaCodec session limits
                for (item in videoItems) {
                    compressSingleItem(item, settings)
                }
            } finally {
                _compressState.update { it.copy(isRunning = false) }
            }
        }
    }

    private suspend fun compressSingleItem(
        item: CompressQueueItem,
        settings: MediaCompressionSettings
    ) {
        updateCompressItem(item.id) {
            it.copy(status = CompressItemStatus.PROCESSING, progress = 0f, errorMessage = null)
        }

        val tempDir = File(appContext.cacheDir, "compress_tmp").apply { mkdirs() }
        val ext = if (item.isVideo) "mp4" else {
            if (settings.mode == CompressionMode.LOSSLESS) "webp" else settings.photoFormat.extension
        }
        val tempOut = File(tempDir, "cmp_${item.id}.$ext")
        var actualOutputFile: File? = null

        try {
            val result = if (item.isVideo) {
                VideoCompressionEngine.compressVideo(
                    context = appContext,
                    uri = item.uri,
                    settings = settings,
                    outputFile = tempOut,
                    onProgress = { p ->
                        updateCompressItem(item.id) { it.copy(progress = p) }
                    }
                )
            } else {
                PhotoCompressionEngine.compressPhoto(
                    context = appContext,
                    uri = item.uri,
                    settings = settings,
                    outputFile = tempOut
                )
            }
            actualOutputFile = result.outputFile

            if (result.skippedAlreadyOptimal) {
                updateCompressItem(item.id) {
                    it.copy(
                        status = CompressItemStatus.SKIPPED,
                        progress = 1f,
                        originalSizeBytes = if (result.originalSizeBytes > 0L) result.originalSizeBytes else it.originalSizeBytes,
                        errorMessage = "Already smaller than compressed output — skipped"
                    )
                }
                return
            }

            val (savedUri, savedName) = GalleryExporter.saveCompressedMediaToGallery(
                context = appContext,
                tempFile = result.outputFile,
                sourceName = item.displayName,
                mimeType = result.mimeType,
                isVideo = item.isVideo
            )

            val formatLabel = result.actualFormatLabel ?: if (item.isVideo) {
                if (settings.mode == CompressionMode.LOSSLESS) {
                    "Lossless MP4 (Remux)"
                } else {
                    "${settings.videoCodec.label} · MP4"
                }
            } else {
                if (settings.mode == CompressionMode.LOSSLESS) {
                    if (result.mimeType == "image/png") "PNG Lossless" else "WebP Lossless"
                } else {
                    "${settings.photoFormat.label} (Lossy)"
                }
            }
            val settingsSummary = if (settings.mode == CompressionMode.LOSSLESS) {
                if (result.usedLossyFallback) {
                    "Visually lossless · Original resolution"
                } else {
                    "Lossless · Original resolution"
                }
            } else if (item.isVideo) {
                val fpsLabel = if (settings.useOriginalFps) "Original FPS" else "${settings.targetFps.toInt()} FPS"
                "${settings.resolution.label} · $fpsLabel · ${settings.qualityPercent}% quality"
            } else {
                "${settings.resolution.label} · ${settings.qualityPercent}% quality"
            }

            updateCompressItem(item.id) {
                it.copy(
                    status = CompressItemStatus.COMPLETED,
                    progress = 1f,
                    originalSizeBytes = if (result.originalSizeBytes > 0L) result.originalSizeBytes else it.originalSizeBytes,
                    compressedSizeBytes = result.compressedSizeBytes,
                    savedUri = savedUri,
                    savedFileName = savedName,
                    savedMimeType = result.mimeType,
                    compressedWidth = result.width,
                    compressedHeight = result.height,
                    appliedFormatLabel = formatLabel,
                    appliedSettingsSummary = settingsSummary,
                    originalReplaced = false
                )
            }
        } catch (ce: CancellationException) {
            updateCompressItem(item.id) {
                it.copy(status = CompressItemStatus.CANCELLED, progress = 0f)
            }
            throw ce
        } catch (t: Throwable) {
            updateCompressItem(item.id) {
                it.copy(
                    status = CompressItemStatus.FAILED,
                    progress = 0f,
                    errorMessage = t.message ?: "Compression failed"
                )
            }
        } finally {
            runCatching { tempOut.delete() }
            actualOutputFile?.let { extra ->
                if (extra != tempOut) runCatching { extra.delete() }
            }
        }
    }

    fun cancelCompression() {
        compressJob?.cancel()
        compressJob = null
        _compressState.update { state ->
            state.copy(
                isRunning = false,
                items = state.items.map {
                    if (it.status == CompressItemStatus.PROCESSING) {
                        it.copy(status = CompressItemStatus.CANCELLED, progress = 0f)
                    } else it
                }
            )
        }
    }

    fun markOriginalsReplaced(itemIds: List<String>) {
        if (itemIds.isEmpty()) return
        val idSet = itemIds.toSet()
        _compressState.update { state ->
            state.copy(
                items = state.items.map { item ->
                    if (item.id in idSet) item.copy(originalReplaced = true) else item
                }
            )
        }
    }

    private fun updateCompressItem(id: String, transform: (CompressQueueItem) -> CompressQueueItem) {
        _compressState.update { state ->
            state.copy(items = state.items.map { if (it.id == id) transform(it) else it })
        }
    }

    // --- History Actions ---

    fun deleteHistoryItem(item: ConversionHistoryEntity, alsoDeleteGalleryFile: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            if (alsoDeleteGalleryFile) {
                GalleryExporter.deleteGalleryFile(appContext, item.contentUri)
            }
            item.thumbnailPath?.let { path ->
                try {
                    File(path).delete()
                } catch (_: Throwable) {
                }
            }
            historyRepo.deleteItem(item.id)
        }
    }

    override fun onCleared() {
        super.onCleared()
        batchEstimateManager.cancelAll()
        _editorState.value.liveGifPreview?.recycleAll()
        _editorState.value.filmstrip.forEach { if (!it.isRecycled) it.recycle() }
        batchThumbCache.values.forEach { bmp -> if (!bmp.isRecycled) bmp.recycle() }
        batchThumbCache.clear()
        compressPreviewJob?.cancel()
        _compressState.value.previewBitmaps?.recycleAll()
        retiredCompressPreview?.recycleAll()
        retiredCompressPreview = null
        activeFrameSource?.close()
    }
}
