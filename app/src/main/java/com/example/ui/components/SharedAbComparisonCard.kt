package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.engine.LoopRepairVerificationResult
import java.util.Locale

/**
 * Real processing statistics for the shared A/B comparison card.
 * Only non-null fields are rendered.
 */
data class AbComparisonStats(
    val originalFrameCount: Int? = null,
    val processedFrameCount: Int? = null,
    val originalFps: Float? = null,
    val processedFps: Float? = null,
    val originalDurationMs: Long? = null,
    val processedDurationMs: Long? = null,
    val aiGeneratedFrames: Int? = null,
    val originalSizeBytes: Long? = null,
    val processedSizeBytes: Long? = null,
    val endpointVerification: LoopRepairVerificationResult? = null
)

/**
 * Shared A/B Before & After comparison component for GIF/WebP, Video Editor, and Compress Media.
 * Switching between Original and Processed never triggers new AI inference.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SharedAbComparisonCard(
    showProcessed: Boolean,
    onShowProcessedChange: (Boolean) -> Unit,
    scrubProgress: Float,
    onScrubProgressChange: (Float) -> Unit,
    stats: AbComparisonStats,
    modifier: Modifier = Modifier,
    isCurrentFrameAiGenerated: Boolean = false
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "A/B Comparison",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = !showProcessed,
                        onClick = { onShowProcessedChange(false) },
                        label = { Text("Original") }
                    )
                    FilterChip(
                        selected = showProcessed,
                        onClick = { onShowProcessedChange(true) },
                        label = { Text("Processed") }
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            Slider(
                value = scrubProgress.coerceIn(0f, 1f),
                onValueChange = { onScrubProgressChange(it.coerceIn(0f, 1f)) },
                valueRange = 0f..1f
            )

            if (showProcessed && isCurrentFrameAiGenerated) {
                Text(
                    text = "AI-generated frame",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (stats.originalFrameCount != null && stats.processedFrameCount != null) {
                    Text(
                        text = "Frames: ${stats.originalFrameCount} → ${stats.processedFrameCount}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (stats.originalFps != null && stats.processedFps != null) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "FPS: %.1f → %.1f",
                            stats.originalFps,
                            stats.processedFps
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (stats.originalDurationMs != null && stats.processedDurationMs != null) {
                    Text(
                        text = String.format(
                            Locale.US,
                            "Duration: %.2fs → %.2fs",
                            stats.originalDurationMs / 1000f,
                            stats.processedDurationMs / 1000f
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (stats.aiGeneratedFrames != null) {
                    Text(
                        text = "AI-generated: ${stats.aiGeneratedFrames} frames",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                if (stats.originalSizeBytes != null && stats.processedSizeBytes != null) {
                    val savedPct = if (stats.originalSizeBytes > 0L) {
                        ((stats.originalSizeBytes - stats.processedSizeBytes) * 100.0 / stats.originalSizeBytes)
                    } else 0.0
                    Text(
                        text = String.format(
                            Locale.US,
                            "Size: %d KB → %d KB (%.0f%%)",
                            stats.originalSizeBytes / 1024L,
                            stats.processedSizeBytes / 1024L,
                            savedPct
                        ),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (stats.endpointVerification != null) {
                AiLoopRepairVerificationBadge(verification = stats.endpointVerification)
            }
        }
    }
}
