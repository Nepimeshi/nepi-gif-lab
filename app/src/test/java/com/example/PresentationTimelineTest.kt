package com.example

import com.example.engine.PresentationTimeline
import com.example.engine.TimelineSlot
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.abs

class PresentationTimelineTest {

    @Test
    fun `gif 10ms quantization preserves total duration without cumulative drift`() {
        // 30 frames at 24 fps = 41,667 us each -> total 1,250,010 us (1250 ms)
        val slots = List(30) { idx ->
            TimelineSlot(ptsUs = idx * 41_667L, durationUs = 41_667L)
        }
        val delaysMs = PresentationTimeline.quantizeForGifDelayMs(slots)
        assertEquals(30, delaysMs.size)
        val totalMs = delaysMs.sum()
        // Without error diffusion, 40ms * 30 = 1200ms (50ms drift). With error diffusion: 1250ms.
        assertEquals(1250L, totalMs)
    }

    @Test
    fun `webp millisecond quantization preserves total duration`() {
        val slots = List(60) { idx ->
            TimelineSlot(ptsUs = idx * 16_667L, durationUs = 16_667L)
        }
        val delaysMs = PresentationTimeline.quantizeForWebpDelayMs(slots)
        assertEquals(60, delaysMs.size)
        val totalMs = delaysMs.sum()
        assert(abs(totalMs - 1000L) <= 1L)
    }
}
