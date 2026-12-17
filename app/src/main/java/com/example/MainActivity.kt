package com.example

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesomeMotion
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.GifBox
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.data.UserPreferencesRepository
import com.example.engine.GalleryExporter
import com.example.engine.IncomingShareResult
import com.example.engine.MediaInputType
import com.example.engine.ShareIntentParser
import com.example.ui.components.LocalStudioHaptics
import com.example.ui.components.StudioActionRow
import com.example.ui.components.rememberStudioHaptics
import com.example.ui.theme.AccentBlue
import com.example.ui.theme.AccentLavender
import com.example.ui.theme.AccentMint
import com.example.ui.screens.BatchConversionScreen
import com.example.ui.screens.CompressScreen
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.ExportScreen
import com.example.ui.screens.HistoryScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.SettingsBottomSheet
import com.example.ui.screens.SupportNepiScreen
import com.example.ui.theme.GifStudioTheme
import com.example.viewmodel.ExportUiState
import com.example.viewmodel.GifStudioViewModel
import com.example.worker.ConversionNotificationHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object StudioRoutes {
    const val HOME = "home"
    const val EDITOR = "editor"
    const val EXPORT = "export"
    const val BATCH = "batch"
    const val COMPRESS = "compress"
    const val HISTORY = "history"
    const val SUPPORT = "support"
}

private data class PendingGalleryShare(
    val items: List<Pair<Uri, MediaInputType>>,
    val skippedCount: Int = 0
)

class MainActivity : ComponentActivity() {

    private val _incomingIntent = MutableStateFlow<Intent?>(null)
    private val incomingIntent: StateFlow<Intent?> = _incomingIntent.asStateFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null && intent != null) {
            _incomingIntent.value = intent
        }
        setContent {
            GifStudioApp(
                incomingIntentFlow = incomingIntent,
                onConsumeIncomingIntent = { _incomingIntent.value = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        _incomingIntent.value = intent
    }
}

@Composable
fun GifStudioApp(
    viewModel: GifStudioViewModel = viewModel(),
    incomingIntentFlow: StateFlow<Intent?> = remember { MutableStateFlow(null) },
    onConsumeIncomingIntent: () -> Unit = {}
) {
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val hapticsPreference by viewModel.hapticsPreference.collectAsStateWithLifecycle()
    val recentHistory by viewModel.recentHistory.collectAsStateWithLifecycle()
    val allHistory by viewModel.allHistory.collectAsStateWithLifecycle()
    val presets by viewModel.presets.collectAsStateWithLifecycle()
    val editorState by viewModel.editorState.collectAsStateWithLifecycle()
    val exportState by viewModel.exportState.collectAsStateWithLifecycle()
    val batchState by viewModel.batchState.collectAsStateWithLifecycle()
    val compressState by viewModel.compressState.collectAsStateWithLifecycle()

    val navController = rememberNavController()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val pendingGalleryShareSaver = remember {
        Saver<PendingGalleryShare?, Bundle>(
            save = { value ->
                value?.let {
                    Bundle().apply {
                        putStringArrayList("uris", ArrayList(it.items.map { p -> p.first.toString() }))
                        putStringArrayList("types", ArrayList(it.items.map { p -> p.second.name }))
                        putInt("skipped", it.skippedCount)
                    }
                }
            },
            restore = { bundle ->
                val uris = bundle.getStringArrayList("uris") ?: emptyList()
                val types = bundle.getStringArrayList("types") ?: emptyList()
                if (uris.isEmpty() || uris.size != types.size) {
                    null
                } else {
                    PendingGalleryShare(
                        items = uris.indices.map { i ->
                            val type = MediaInputType.entries.firstOrNull { it.name == types[i] }
                                ?: MediaInputType.VIDEO
                            Uri.parse(uris[i]) to type
                        },
                        skippedCount = bundle.getInt("skipped", 0)
                    )
                }
            }
        )
    }
    var pendingGalleryShare by rememberSaveable(stateSaver = pendingGalleryShareSaver) {
        mutableStateOf(null)
    }

    val studioHaptics = rememberStudioHaptics(hapticsPreference)
    val effectiveHapticsToggle = hapticsPreference
        ?: UserPreferencesRepository.isSystemHapticsEnabled(context)

    // Scoped-storage approval launcher for "Replace Original" post-compression deletion
    var pendingReplaceItemIds by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val deleteOriginalLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && pendingReplaceItemIds.isNotEmpty()) {
            val count = pendingReplaceItemIds.size
            viewModel.markOriginalsReplaced(pendingReplaceItemIds)
            scope.launch {
                snackbarHostState.showSnackbar(
                    "Replaced $count original file(s) with compressed copy."
                )
            }
        }
        pendingReplaceItemIds = emptyList()
    }

    fun handleReplaceOriginals(itemsToReplace: List<com.example.viewmodel.CompressQueueItem>) {
        if (itemsToReplace.isEmpty()) return
        val ids = itemsToReplace.map { it.id }
        val uris = itemsToReplace.map { it.uri }
        when (val outcome = GalleryExporter.requestDeleteOriginalMedia(context, uris)) {
            GalleryExporter.DeleteOriginalResult.Deleted -> {
                viewModel.markOriginalsReplaced(ids)
                scope.launch {
                    snackbarHostState.showSnackbar(
                        "Replaced ${ids.size} original file(s) with compressed copy."
                    )
                }
            }
            is GalleryExporter.DeleteOriginalResult.NeedsConfirmation -> {
                pendingReplaceItemIds = ids
                deleteOriginalLauncher.launch(
                    IntentSenderRequest.Builder(outcome.intentSender).build()
                )
            }
            is GalleryExporter.DeleteOriginalResult.Unavailable -> {
                scope.launch {
                    snackbarHostState.showSnackbar(outcome.reason)
                }
            }
        }
    }

    // Android 13+ optional notification permission request (conversion runs either way)
    var pendingNotificationActionKey by rememberSaveable { mutableStateOf<String?>(null) }
    var notificationPermissionAsked by rememberSaveable { mutableStateOf(false) }

    fun executeNotificationActionKey(key: String) {
        when {
            key == "SINGLE_EXPORT_NAV" -> {
                viewModel.startSingleExport()
                navController.navigate(StudioRoutes.EXPORT) { launchSingleTop = true }
            }
            key == "SINGLE_EXPORT_ONLY" -> viewModel.startSingleExport()
            key == "BATCH_EXPORT" -> viewModel.startBatchConversion()
            key.startsWith("RETRY_BATCH:") -> viewModel.retryBatchItem(key.removePrefix("RETRY_BATCH:"))
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        notificationPermissionAsked = true
        pendingNotificationActionKey?.let(::executeNotificationActionKey)
        pendingNotificationActionKey = null
    }

    fun runWithOptionalNotificationPermission(actionKey: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !notificationPermissionAsked &&
            !ConversionNotificationHelper.canPostNotifications(context)
        ) {
            pendingNotificationActionKey = actionKey
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            executeNotificationActionKey(actionKey)
        }
    }

    // Handle incoming Android Share intents (ACTION_SEND / ACTION_SEND_MULTIPLE) and notification taps
    LaunchedEffect(incomingIntentFlow) {
        incomingIntentFlow.collect { currentIntent ->
            if (currentIntent == null) return@collect
            onConsumeIncomingIntent()

            val navTarget = currentIntent.getStringExtra(ConversionNotificationHelper.EXTRA_NAV_DESTINATION)
            if (!navTarget.isNullOrBlank()) {
                when (navTarget) {
                    StudioRoutes.EXPORT -> navController.navigate(StudioRoutes.EXPORT) { launchSingleTop = true }
                    StudioRoutes.BATCH -> navController.navigate(StudioRoutes.BATCH) { launchSingleTop = true }
                }
                return@collect
            }

            val shareResult = withContext(Dispatchers.IO) {
                ShareIntentParser.parse(context, currentIntent)
            }
            when (shareResult) {
                IncomingShareResult.None -> Unit
                is IncomingShareResult.Single -> {
                    pendingGalleryShare = PendingGalleryShare(
                        items = listOf(shareResult.uri to shareResult.mediaType)
                    )
                }
                is IncomingShareResult.Multiple -> {
                    val typedItems = withContext(Dispatchers.IO) {
                        shareResult.uris.map { uri ->
                            val type = ShareIntentParser.detectSupportedMediaType(context, uri)
                                ?: MediaInputType.VIDEO
                            uri to type
                        }
                    }
                    pendingGalleryShare = PendingGalleryShare(
                        items = typedItems,
                        skippedCount = shareResult.skippedCount
                    )
                }
                is IncomingShareResult.CompressMedia -> {
                    pendingGalleryShare = PendingGalleryShare(
                        items = shareResult.items,
                        skippedCount = shareResult.skippedCount
                    )
                }
                is IncomingShareResult.Unsupported -> {
                    snackbarHostState.showSnackbar(shareResult.message)
                }
            }
        }
    }

    // Zero-permission Android Photo Picker for single video import
    val singleVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermissionBestEffort(context, uri)
            viewModel.loadVideoForEditor(uri)
            navController.navigate(StudioRoutes.EDITOR) {
                launchSingleTop = true
            }
        }
    }

    // System file picker for single animated GIF import (preserves complete animation bytes)
    val singleGifPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            takePersistableReadPermissionBestEffort(context, uri)
            viewModel.loadVideoForEditor(uri)
            navController.navigate(StudioRoutes.EDITOR) {
                launchSingleTop = true
            }
        }
    }

    // System multi-document picker for mixed video & animated GIF batch conversion
    val multiMediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { takePersistableReadPermissionBestEffort(context, it) }
            viewModel.addBatchVideos(uris)
            if (navController.currentDestination?.route != StudioRoutes.BATCH) {
                navController.navigate(StudioRoutes.BATCH) {
                    launchSingleTop = true
                }
            }
        }
    }

    // System multi-document picker for lossless & lossy photo/video compression
    val compressMediaPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            uris.forEach { takePersistableReadPermissionBestEffort(context, it) }
            viewModel.addCompressItems(uris)
            if (navController.currentDestination?.route != StudioRoutes.COMPRESS) {
                navController.navigate(StudioRoutes.COMPRESS) {
                    launchSingleTop = true
                }
            }
        }
    }

    fun mediaTypeDisplayLabel(mimeType: String): String = when {
        mimeType.equals("image/webp", ignoreCase = true) -> "Animated WebP"
        mimeType.equals("image/gif", ignoreCase = true) -> "GIF"
        mimeType.startsWith("image/") -> "Photo"
        mimeType.startsWith("video/") -> "Video"
        else -> "Media"
    }

    fun openExternalMedia(uri: Uri, mimeType: String = "image/gif") {
        val label = mediaTypeDisplayLabel(mimeType)
        launchSafeIntent(context, GalleryExporter.buildOpenViewerIntent(uri, mimeType)) {
            scope.launch {
                snackbarHostState.showSnackbar("No external $label viewer app found on this device.")
            }
        }
    }

    fun shareMedia(uri: Uri, mimeType: String = "image/gif") {
        val label = mediaTypeDisplayLabel(mimeType)
        launchSafeIntent(context, GalleryExporter.buildShareIntent(uri, "Share $label", mimeType)) {
            scope.launch {
                snackbarHostState.showSnackbar("Unable to open Android share sheet.")
            }
        }
    }

    fun openExternalGif(uri: Uri) = openExternalMedia(uri, "image/gif")

    fun shareGif(uri: Uri) = shareMedia(uri, "image/gif")

    CompositionLocalProvider(LocalStudioHaptics provides studioHaptics) {
        GifStudioTheme(themeMode = themeMode) {
            Scaffold(
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(snackbarHostState) },
                modifier = Modifier.fillMaxSize()
            ) { innerPadding ->
                NavHost(
                    navController = navController,
                    startDestination = StudioRoutes.HOME,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    composable(StudioRoutes.HOME) {
                        HomeScreen(
                            recentHistory = recentHistory,
                            onImportSingleVideo = {
                                singleVideoPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                                )
                            },
                            onImportSingleGif = {
                                singleGifPicker.launch(arrayOf("image/gif", "image/webp"))
                            },
                            onImportBatchVideos = {
                                multiMediaPicker.launch(arrayOf("video/*", "image/gif", "image/webp"))
                            },
                            onOpenCompress = {
                                compressMediaPicker.launch(arrayOf("image/*", "video/*"))
                            },
                            onOpenHistory = {
                                navController.navigate(StudioRoutes.HISTORY) {
                                    launchSingleTop = true
                                }
                            },
                            onOpenSettings = { showSettings = true },
                            onOpenGif = ::openExternalGif,
                            onShareGif = ::shareGif,
                            onOpenMedia = ::openExternalMedia,
                            onShareMedia = ::shareMedia,
                            onOpenSupport = {
                                navController.navigate(StudioRoutes.SUPPORT) {
                                    launchSingleTop = true
                                }
                            }
                        )
                    }

                    composable(StudioRoutes.EDITOR) {
                        EditorScreen(
                            state = editorState,
                            onBack = { navController.popBackStack() },
                            onExportClick = {
                                runWithOptionalNotificationPermission("SINGLE_EXPORT_NAV")
                            },
                            onPreviewModeChange = viewModel::setPreviewMode,
                            onTabChange = viewModel::setActiveEditorTab,
                            onUpdateSettings = viewModel::updateEditorSettings,
                            onSeek = viewModel::setPlaybackPosition,
                            onTogglePlay = viewModel::togglePlayPause,
                            onStepFrame = viewModel::stepFrame,
                            onApplyAspectRatio = viewModel::applyAspectRatioPreset,
                            onRotate90 = viewModel::rotate90Degrees,
                            onToggleCropOverlay = viewModel::toggleCropOverlay,
                            onResetDefaults = {
                                viewModel.resetSettingsToDefaults()
                                scope.launch {
                                    snackbarHostState.showSnackbar("Conversion settings reset to defaults")
                                }
                            },
                            onRequestOriginalFrame = viewModel::decodeOriginalFrame,
                            onRetryGifPreview = viewModel::retryLiveGifPreview,
                            presets = presets,
                            onApplyPreset = { preset ->
                                viewModel.applyPresetToEditor(preset)
                                scope.launch {
                                    snackbarHostState.showSnackbar("Applied preset \"${preset.name}\"")
                                }
                            },
                            onSavePreset = { name ->
                                viewModel.saveCurrentEditorSettingsAsPreset(name)
                                scope.launch {
                                    snackbarHostState.showSnackbar("Saved preset \"$name\"")
                                }
                            },
                            onRenamePreset = viewModel::renamePreset,
                            onDeletePreset = { id ->
                                viewModel.deletePreset(id)
                                scope.launch {
                                    snackbarHostState.showSnackbar("Deleted preset")
                                }
                            },
                            onAnalyzeTargetSize = { bytes -> viewModel.analyzeTargetFileSize(bytes) },
                            onAnalyzeTargetSizeWithStrategy = viewModel::analyzeTargetFileSize,
                            onAcceptTargetSizeRecommendation = {
                                viewModel.acceptTargetSizeRecommendation()
                                scope.launch {
                                    snackbarHostState.showSnackbar("Applied target file size settings")
                                }
                            },
                            onDismissTargetSizeRecommendation = viewModel::dismissTargetSizeRecommendation,
                            onPreviewViewportChanged = viewModel::onPreviewViewportSizeChanged,
                            onToggleSeamlessLoop = viewModel::toggleSeamlessLoop,
                            onCancelSeamlessLoopSearch = viewModel::cancelSeamlessLoopSearch,
                            onRetrySeamlessLoopSearch = viewModel::retrySeamlessLoopSearch,
                            onUseBestLoopCandidate = viewModel::useBestLoopCandidate
                        )
                    }

                    composable(StudioRoutes.EXPORT) {
                        val activeMime = (exportState as? ExportUiState.Success)
                            ?.result?.stats?.outputFormat?.mimeType
                            ?: editorState.settings.outputFormat.mimeType
                        ExportScreen(
                            state = exportState,
                            outputFormat = editorState.settings.outputFormat,
                            onCancelExport = viewModel::cancelSingleExport,
                            onRetryExport = {
                                runWithOptionalNotificationPermission("SINGLE_EXPORT_ONLY")
                            },
                            onShareGif = { uri -> shareMedia(uri, activeMime) },
                            onOpenGif = { uri -> openExternalMedia(uri, activeMime) },
                            onDone = {
                                viewModel.resetExportState()
                                navController.popBackStack(StudioRoutes.HOME, inclusive = false)
                            },
                            onBackToEditor = {
                                viewModel.resetExportState()
                                navController.popBackStack()
                            }
                        )
                    }

                    composable(StudioRoutes.BATCH) {
                        BatchConversionScreen(
                            state = batchState,
                            onBack = { navController.popBackStack() },
                            onAddVideos = {
                                multiMediaPicker.launch(arrayOf("video/*", "image/gif", "image/webp"))
                            },
                            onRemoveItem = viewModel::removeBatchItem,
                            onClearQueue = viewModel::clearBatchQueue,
                            onUpdateSharedSettings = viewModel::updateBatchSharedSettings,
                            onResetDefaults = {
                                viewModel.resetSettingsToDefaults()
                                scope.launch {
                                    snackbarHostState.showSnackbar("Batch settings reset to defaults")
                                }
                            },
                            onStartBatch = {
                                runWithOptionalNotificationPermission("BATCH_EXPORT")
                            },
                            onCancelBatch = viewModel::cancelBatchConversion,
                            onOpenGif = { uri ->
                                val mime = batchState.items
                                    .firstOrNull { it.savedResult?.contentUri == uri }
                                    ?.savedResult?.stats?.outputFormat?.mimeType
                                    ?: batchState.sharedSettings.outputFormat.mimeType
                                openExternalMedia(uri, mime)
                            },
                            onShareGif = { uri ->
                                val mime = batchState.items
                                    .firstOrNull { it.savedResult?.contentUri == uri }
                                    ?.savedResult?.stats?.outputFormat?.mimeType
                                    ?: batchState.sharedSettings.outputFormat.mimeType
                                shareMedia(uri, mime)
                            },
                            presets = presets,
                            onApplyPresetToBatch = { preset ->
                                viewModel.applyPresetToBatch(preset)
                                scope.launch {
                                    snackbarHostState.showSnackbar("Applied preset \"${preset.name}\" to batch")
                                }
                            },
                            onSaveBatchPreset = { name ->
                                viewModel.saveBatchSettingsAsPreset(name)
                                scope.launch {
                                    snackbarHostState.showSnackbar("Saved preset \"$name\"")
                                }
                            },
                            onRenamePreset = viewModel::renamePreset,
                            onDeletePreset = viewModel::deletePreset,
                            onMoveItemUp = viewModel::moveBatchItemUp,
                            onMoveItemDown = viewModel::moveBatchItemDown,
                            onRetryItem = { id ->
                                runWithOptionalNotificationPermission("RETRY_BATCH:$id")
                            },
                            onCancelItem = viewModel::cancelActiveBatchItem,
                            onRemoveCompleted = viewModel::removeCompletedBatchItems,
                            onSetItemCustomSettings = viewModel::setBatchItemCustomSettings
                        )
                    }

                    composable(StudioRoutes.COMPRESS) {
                        CompressScreen(
                            state = compressState,
                            onBack = { navController.popBackStack() },
                            onAddMedia = {
                                compressMediaPicker.launch(arrayOf("image/*", "video/*"))
                            },
                            onRemoveItem = viewModel::removeCompressItem,
                            onClearQueue = viewModel::clearCompressQueue,
                            onUpdateSettings = viewModel::updateCompressSettings,
                            onAnalyzeTargetSize = { bytes -> viewModel.analyzeCompressTargetSize(bytes) },
                            onAnalyzeTargetSizeWithStrategy = viewModel::analyzeCompressTargetSize,
                            onAcceptTargetSize = viewModel::acceptCompressTargetSize,
                            onDismissTargetSize = viewModel::dismissCompressTargetSize,
                            onStartCompression = viewModel::startCompression,
                            onCancelCompression = viewModel::cancelCompression,
                            onOpenMedia = ::openExternalMedia,
                            onShareMedia = { uri, mime -> shareMedia(uri, mime) },
                            onSelectPreviewItem = viewModel::selectCompressPreviewItem,
                            onReplaceOriginal = { item -> handleReplaceOriginals(listOf(item)) },
                            onReplaceAllOriginals = {
                                val targets = compressState.items.filter {
                                    it.status == com.example.viewmodel.CompressItemStatus.COMPLETED && !it.originalReplaced
                                }
                                handleReplaceOriginals(targets)
                            }
                        )
                    }

                    composable(StudioRoutes.HISTORY) {
                        HistoryScreen(
                            items = allHistory,
                            onBack = { navController.popBackStack() },
                            onOpenGif = ::openExternalGif,
                            onShareGif = ::shareGif,
                            onOpenMedia = ::openExternalMedia,
                            onShareMedia = ::shareMedia,
                            onDeleteItem = { item, deleteGallery ->
                                viewModel.deleteHistoryItem(item, deleteGallery)
                                scope.launch {
                                    snackbarHostState.showSnackbar("Removed from history")
                                }
                            }
                        )
                    }

                    composable(StudioRoutes.SUPPORT) {
                        SupportNepiScreen(
                            onBack = { navController.popBackStack() },
                            onAddressCopied = { option ->
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        "Copied ${option.ticker} (${option.networkName}) address"
                                    )
                                }
                            }
                        )
                    }
                }

                if (showSettings) {
                    SettingsBottomSheet(
                        currentThemeMode = themeMode,
                        hapticsEnabled = effectiveHapticsToggle,
                        onSelectThemeMode = viewModel::setThemeMode,
                        onToggleHaptics = viewModel::setHapticsEnabled,
                        onResetDefaults = {
                            viewModel.resetSettingsToDefaults()
                            Toast.makeText(context, "Default settings restored", Toast.LENGTH_SHORT).show()
                        },
                        onDismiss = { showSettings = false }
                    )
                }

                pendingGalleryShare?.let { pendingShare ->
                    ShareActionChooserSheet(
                        share = pendingShare,
                        onOpenCompress = { items ->
                            viewModel.addTypedCompressItems(items)
                            navController.navigate(StudioRoutes.COMPRESS) {
                                launchSingleTop = true
                            }
                            val excludedIncompatible = (pendingShare.items.size - items.size).coerceAtLeast(0)
                            val totalSkipped = pendingShare.skippedCount + excludedIncompatible
                            if (totalSkipped > 0) {
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        "Loaded ${items.size} file(s); excluded $totalSkipped non-compressible item(s)."
                                    )
                                }
                            }
                            pendingGalleryShare = null
                        },
                        onOpenEditorOrBatch = { uris ->
                            if (uris.size == 1) {
                                viewModel.loadVideoForEditor(uris.first())
                                navController.navigate(StudioRoutes.EDITOR) {
                                    launchSingleTop = true
                                }
                            } else {
                                viewModel.addBatchVideos(uris)
                                navController.navigate(StudioRoutes.BATCH) {
                                    launchSingleTop = true
                                }
                            }
                            val excludedIncompatible = (pendingShare.items.size - uris.size).coerceAtLeast(0)
                            val totalSkipped = pendingShare.skippedCount + excludedIncompatible
                            if (totalSkipped > 0) {
                                scope.launch {
                                    snackbarHostState.showSnackbar(
                                        "Loaded ${uris.size} file(s); excluded $totalSkipped photo/unsupported item(s)."
                                    )
                                }
                            }
                            pendingGalleryShare = null
                        },
                        onDismiss = { pendingGalleryShare = null }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ShareActionChooserSheet(
    share: PendingGalleryShare,
    onOpenCompress: (List<Pair<Uri, MediaInputType>>) -> Unit,
    onOpenEditorOrBatch: (List<Uri>) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val items = share.items
    val types = remember(items) { items.map { it.second }.toSet() }

    val hasImages = MediaInputType.IMAGE in types
    val hasVideos = MediaInputType.VIDEO in types
    val hasGifsOrWebp = MediaInputType.GIF in types || MediaInputType.WEBP in types

    val isImagesOnly = hasImages && !hasVideos && !hasGifsOrWebp
    val isGifsOrWebpOnly = hasGifsOrWebp && !hasImages && !hasVideos
    val isVideosOnly = hasVideos && !hasImages && !hasGifsOrWebp

    val summaryLabel = when {
        isImagesOnly -> "${items.size} photo(s) shared from Gallery"
        isGifsOrWebpOnly -> "${items.size} GIF / WebP file(s) shared from Gallery"
        isVideosOnly -> "${items.size} video(s) shared from Gallery"
        else -> "${items.size} mixed media file(s) shared from Gallery"
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.surfaceContainerHigh
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp)
        ) {
            Text(
                text = "What would you like to do?",
                style = MaterialTheme.typography.titleLarge,
                color = colors.onSurface
            )
            Text(
                text = summaryLabel,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )

            when {
                // Images only -> Compress only
                isImagesOnly -> {
                    StudioActionRow(
                        title = if (items.size == 1) "Compress Photo" else "Compress ${items.size} Photos",
                        subtitle = "Lossless or lossy compression, resize & target file size",
                        icon = Icons.Rounded.Compress,
                        iconAccent = AccentMint,
                        onClick = { onOpenCompress(items) }
                    )
                }

                // GIFs and WebP only -> Import, Edit and Convert only
                isGifsOrWebpOnly -> {
                    StudioActionRow(
                        title = "Import, Edit & Convert",
                        subtitle = if (items.size == 1) {
                            "Trim, crop, adjust speed & convert GIF ↔ WebP"
                        } else {
                            "Edit & convert ${items.size} GIF / WebP files in Batch"
                        },
                        icon = Icons.Rounded.GifBox,
                        iconAccent = AccentLavender,
                        onClick = { onOpenEditorOrBatch(items.map { it.first }) }
                    )
                }

                // Videos only -> Import Video & Compress
                isVideosOnly -> {
                    StudioActionRow(
                        title = if (items.size == 1) "Import Video" else "Import ${items.size} Videos",
                        subtitle = "Turn into animated GIF or WebP with trim, crop & live preview",
                        icon = Icons.Rounded.VideoLibrary,
                        iconAccent = AccentLavender,
                        onClick = { onOpenEditorOrBatch(items.map { it.first }) }
                    )
                    StudioActionRow(
                        title = if (items.size == 1) "Compress Video" else "Compress ${items.size} Videos",
                        subtitle = "Lossless or lossy H.265 / H.264 compression & target size",
                        icon = Icons.Rounded.Compress,
                        iconAccent = AccentMint,
                        onClick = { onOpenCompress(items) }
                    )
                }

                // Mixed share -> Compress eligible photos/videos, and Batch convert eligible videos/GIFs/WebP
                else -> {
                    val compressible = items.filter { it.second == MediaInputType.IMAGE || it.second == MediaInputType.VIDEO }
                    val convertible = items.filter { it.second != MediaInputType.IMAGE }
                    if (compressible.isNotEmpty()) {
                        val excludedCompress = items.size - compressible.size
                        val sub = if (excludedCompress > 0) {
                            "Compress photos & videos (excludes $excludedCompress GIF/WebP)"
                        } else {
                            "Lossless or lossy compression for photos & videos"
                        }
                        StudioActionRow(
                            title = "Compress Media (${compressible.size})",
                            subtitle = sub,
                            icon = Icons.Rounded.Compress,
                            iconAccent = AccentMint,
                            onClick = { onOpenCompress(compressible) }
                        )
                    }
                    if (convertible.isNotEmpty()) {
                        val excludedConvert = items.size - convertible.size
                        val sub = if (excludedConvert > 0) {
                            "Convert videos, GIFs & WebP (excludes $excludedConvert photo(s))"
                        } else {
                            "Turn videos, GIFs & WebP into animated GIF / WebP"
                        }
                        StudioActionRow(
                            title = "Import & Convert (${convertible.size})",
                            subtitle = sub,
                            icon = Icons.Rounded.AutoAwesomeMotion,
                            iconAccent = AccentBlue,
                            onClick = { onOpenEditorOrBatch(convertible.map { it.first }) }
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}

private fun takePersistableReadPermissionBestEffort(context: Context, uri: Uri) {
    try {
        context.contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    } catch (_: Throwable) {
        // Not all document providers grant persistable permissions; transient grants still work.
    }
}

private fun launchSafeIntent(
    context: Context,
    intent: Intent,
    onFailure: () -> Unit
) {
    try {
        context.startActivity(intent)
    } catch (_: Throwable) {
        onFailure()
    }
}
