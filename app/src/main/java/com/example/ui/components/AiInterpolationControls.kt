package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.engine.InterpolationModelManager
import com.example.engine.InterpolationModelState
import com.example.engine.SmoothMotionMode
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Reusable AI Smooth Motion control section (RIFE 4.9 ONNX).
 * Shared across GIF Maker, Animated WebP, Video Editor, and Video Compression.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiSmoothMotionSection(
    enabled: Boolean,
    mode: SmoothMotionMode,
    customFps: Float,
    onEnabledChange: (Boolean) -> Unit,
    onModeChange: (SmoothMotionMode) -> Unit,
    onCustomFpsChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String = "Generate intermediate frames with RIFE 4.9 AI (downloads ~20 MB model on first use)"
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialogState by remember { mutableStateOf<InterpolationModelState?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    dialogState?.let { currentState ->
        AiModelDownloadDialog(
            state = currentState,
            onConfirmDownload = {
                if (downloadJob?.isActive == true) return@AiModelDownloadDialog
                val manager = InterpolationModelManager(context)
                dialogState = InterpolationModelState.Downloading(0L, InterpolationModelManager.MODEL_SIZE_BYTES, 0f)
                downloadJob = scope.launch {
                    val res = manager.ensureModelDownloaded { prog ->
                        dialogState = prog
                    }
                    if (res.isSuccess) {
                        dialogState = null
                        onEnabledChange(true)
                    } else {
                        dialogState = InterpolationModelState.Error(
                            res.exceptionOrNull()?.message ?: "Download failed"
                        )
                    }
                }
            },
            onDismiss = {
                downloadJob?.cancel()
                dialogState = null
            },
            onCancelDownload = {
                downloadJob?.cancel()
                dialogState = null
            }
        )
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "AI Smooth Motion",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = enabled,
                onCheckedChange = { checked ->
                    if (checked && !InterpolationModelManager(context).isModelReady()) {
                        dialogState = InterpolationModelState.NotDownloaded
                    } else {
                        onEnabledChange(checked)
                    }
                }
            )
        }

        AnimatedVisibility(visible = enabled) {
            Column(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        SmoothMotionMode.X2,
                        SmoothMotionMode.X3,
                        SmoothMotionMode.X4,
                        SmoothMotionMode.CUSTOM
                    ).forEach { option ->
                        FilterChip(
                            selected = mode == option,
                            onClick = { onModeChange(option) },
                            label = { Text(option.label) }
                        )
                    }
                }

                if (mode == SmoothMotionMode.CUSTOM) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Target FPS: ${customFps.roundToInt()} fps",
                        style = MaterialTheme.typography.labelMedium
                    )
                    Slider(
                        value = customFps.coerceIn(15f, 120f),
                        onValueChange = onCustomFpsChange,
                        valueRange = 15f..120f
                    )
                }
            }
        }
    }
}

/**
 * Reusable AI Loop Repair control section for GIF and Animated WebP.
 * Automatically determines the optimal number of transition frames.
 */
@Composable
fun AiLoopRepairSection(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialogState by remember { mutableStateOf<InterpolationModelState?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    dialogState?.let { currentState ->
        AiModelDownloadDialog(
            state = currentState,
            onConfirmDownload = {
                if (downloadJob?.isActive == true) return@AiModelDownloadDialog
                val manager = InterpolationModelManager(context)
                dialogState = InterpolationModelState.Downloading(0L, InterpolationModelManager.MODEL_SIZE_BYTES, 0f)
                downloadJob = scope.launch {
                    val res = manager.ensureModelDownloaded { prog ->
                        dialogState = prog
                    }
                    if (res.isSuccess) {
                        dialogState = null
                        onEnabledChange(true)
                    } else {
                        dialogState = InterpolationModelState.Error(
                            res.exceptionOrNull()?.message ?: "Download failed"
                        )
                    }
                }
            },
            onDismiss = {
                downloadJob?.cancel()
                dialogState = null
            },
            onCancelDownload = {
                downloadJob?.cancel()
                dialogState = null
            }
        )
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = "AI Loop Repair",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "Automatically bridge clip end back to start when no natural loop is found",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = enabled,
            onCheckedChange = { checked ->
                if (checked && !InterpolationModelManager(context).isModelReady()) {
                    dialogState = InterpolationModelState.NotDownloaded
                } else {
                    onEnabledChange(checked)
                }
            }
        )
    }
}

/**
 * Explicit post-encode verification badge for AI Loop Repair.
 */
@Composable
fun AiLoopRepairVerificationBadge(
    verification: com.example.engine.LoopRepairVerificationResult,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth().padding(top = 6.dp)) {
        if (verification.exportVerificationPassed) {
            Text(
                text = "AI Loop Repair Successful",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "100% Pixel-Identical Loop Endpoints",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "• AI-generated transition: Verified.\n• First and final displayed frames: Pixel-identical.\n• Export verification: Passed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            Text(
                text = "Exact endpoint verification failed",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (verification.hasArtifactWarning) {
            Text(
                text = "Warning: Endpoints differ significantly; intermediate frames may show motion artifacts.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
    }
}
