package com.example.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.engine.InterpolationModelState
import java.util.Locale

/**
 * In-app confirmation, progress, and error-recovery dialog for downloading
 * the pinned RIFE 4.9 ONNX model (~20.46 MB).
 */
@Composable
fun AiModelDownloadDialog(
    state: InterpolationModelState,
    onConfirmDownload: () -> Unit,
    onDismiss: () -> Unit,
    onCancelDownload: () -> Unit
) {
    when (state) {
        is InterpolationModelState.NotDownloaded -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("AI Model Required") },
                text = {
                    Text(
                        "Nepi Media Lab needs to download the RIFE 4.9 AI model to generate interpolated frames. " +
                            "The download is approximately 20.46 MB and will be stored privately inside the app."
                    )
                },
                confirmButton = {
                    Button(onClick = onConfirmDownload) {
                        Text("Download")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Not Now")
                    }
                }
            )
        }
        is InterpolationModelState.Downloading -> {
            val downloadedMb = state.downloadedBytes / (1024.0 * 1024.0)
            val totalMb = state.totalBytes.coerceAtLeast(1L) / (1024.0 * 1024.0)
            AlertDialog(
                onDismissRequest = {},
                title = { Text("Downloading RIFE 4.9 Model") },
                text = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        LinearProgressIndicator(
                            progress = { state.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = String.format(
                                Locale.US,
                                "%.2f MB / %.2f MB (%.0f%%)",
                                downloadedMb,
                                totalMb,
                                state.progress * 100f
                            ),
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = onCancelDownload) {
                        Text("Cancel")
                    }
                }
            )
        }
        is InterpolationModelState.Error -> {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Model Download Failed") },
                text = { Text(state.message) },
                confirmButton = {
                    Button(onClick = onConfirmDownload) {
                        Text("Retry")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) {
                        Text("Not Now")
                    }
                }
            )
        }
        is InterpolationModelState.Ready -> Unit
    }
}
