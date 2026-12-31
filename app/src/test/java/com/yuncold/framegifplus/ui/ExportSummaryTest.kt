package com.yuncold.framegifplus.ui

import com.yuncold.framegifplus.engine.GifStats
import com.yuncold.framegifplus.queue.ConversionTask
import org.junit.Assert.assertEquals
import org.junit.Test

class ExportSummaryTest {
    @Test fun estimatesAndFinalParametersAreDistinct() {
        val planned = GifStats(24, 128, 72)
        assertEquals("预计 72 帧 · 24 帧/秒 · 最多 128 色", planned.summary(true))
        val actual = GifStats(18, 80, 54, 3000)
        val task = ConversionTask("example", "example.gif", stats = actual)
        assertEquals("54 帧 · 18 帧/秒 · 最多 80 色", task.mediaResult().stats?.summary(false))
    }

    @Test fun olderFilesOnlyShowAvailableValues() {
        assertEquals("2 帧 · 平均 8.0 帧/秒", GifStats(frames = 2, durationMs = 250).summary(false))
        assertEquals("12 帧/秒 · 最多 64 色", GifStats(12, 64).summary(true))
    }
}
