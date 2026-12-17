package com.example.engine

import kotlin.math.roundToLong

/**
 * Unified presentation-timestamp entry for video, GIF, and Animated WebP pipelines.
 */
data class TimelineSlot(
    val ptsUs: Long,
    val durationUs: Long,
    val isInterpolated: Boolean = false
)

/**
 * Shared presentation-timestamp utilities that preserve VFR timing, frame ordering,
 * and total output duration without cumulative rounding drift.
 */
object PresentationTimeline {

    /**
     * Quantizes microsecond frame durations to GIF's 10 ms (centisecond) granularity
     * using cumulative error diffusion so total duration stays accurate.
     */
    fun quantizeForGifDelayMs(slots: List<TimelineSlot>): List<Long> {
        if (slots.isEmpty()) return emptyList()
        val result = ArrayList<Long>(slots.size)
        var errorUs = 0.0
        for (slot in slots) {
            val targetUs = slot.durationUs.coerceAtLeast(10_000L) + errorUs
            val centiseconds = (targetUs / 10_000.0).roundToLong().coerceAtLeast(1L)
            val quantizedUs = centiseconds * 10_000L
            errorUs = targetUs - quantizedUs
            result.add(centiseconds * 10L)
        }
        return result
    }

    /**
     * Quantizes microsecond frame durations to Animated WebP millisecond granularity
     * using cumulative error diffusion.
     */
    fun quantizeForWebpDelayMs(slots: List<TimelineSlot>): List<Long> {
        if (slots.isEmpty()) return emptyList()
        val result = ArrayList<Long>(slots.size)
        var errorUs = 0.0
        for (slot in slots) {
            val targetUs = slot.durationUs.coerceAtLeast(1_000L) + errorUs
            val ms = (targetUs / 1_000.0).roundToLong().coerceAtLeast(1L)
            val quantizedUs = ms * 1_000L
            errorUs = targetUs - quantizedUs
            result.add(ms)
        }
        return result
    }
}
