package com.example

import com.example.widget.MiniAppWidgetProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetAutoRefreshPolicyTest {

    @Test
    fun `computeNextAutoRefreshDelayMs caps retry when skipped while screen is off`() {
        val thirtyMin = 30 * 60_000L
        assertEquals(
            thirtyMin,
            MiniAppWidgetProvider.computeNextAutoRefreshDelayMs(thirtyMin, skippedWhileScreenOff = false)
        )
        assertEquals(
            MiniAppWidgetProvider.CATCH_UP_RETRY_MS,
            MiniAppWidgetProvider.computeNextAutoRefreshDelayMs(thirtyMin, skippedWhileScreenOff = true)
        )
        // Shorter intervals are preserved rather than lengthened to CATCH_UP_RETRY_MS
        val twoMin = 2 * 60_000L
        assertEquals(
            twoMin,
            MiniAppWidgetProvider.computeNextAutoRefreshDelayMs(twoMin, skippedWhileScreenOff = true)
        )
        // Sub-minimum intervals clamp up to MIN_AUTO_REFRESH_MS
        assertEquals(
            MiniAppWidgetProvider.MIN_AUTO_REFRESH_MS,
            MiniAppWidgetProvider.computeNextAutoRefreshDelayMs(10_000L, skippedWhileScreenOff = false)
        )
    }

    @Test
    fun `shouldRunCatchUpRefresh respects skipped flag, elapsed interval, and invalid states`() {
        val interval = 30 * 60_000L
        val now = 10_000_000L

        // Disabled / sub-minimum interval never runs
        assertFalse(
            MiniAppWidgetProvider.shouldRunCatchUpRefresh(
                nowMs = now,
                lastAutoRefreshAtMs = now - interval,
                intervalMs = 0L,
                skippedWhileScreenOff = true
            )
        )
        // Explicit screen-off skip always triggers catch-up once interactive
        assertTrue(
            MiniAppWidgetProvider.shouldRunCatchUpRefresh(
                nowMs = now,
                lastAutoRefreshAtMs = now - 1_000L,
                intervalMs = interval,
                skippedWhileScreenOff = true
            )
        )
        // No baseline timestamp and not skipped: wait for first scheduled tick
        assertFalse(
            MiniAppWidgetProvider.shouldRunCatchUpRefresh(
                nowMs = now,
                lastAutoRefreshAtMs = 0L,
                intervalMs = interval,
                skippedWhileScreenOff = false
            )
        )
        // Not elapsed yet
        assertFalse(
            MiniAppWidgetProvider.shouldRunCatchUpRefresh(
                nowMs = now,
                lastAutoRefreshAtMs = now - (interval - 1L),
                intervalMs = interval,
                skippedWhileScreenOff = false
            )
        )
        // Elapsed full interval or more -> catch up
        assertTrue(
            MiniAppWidgetProvider.shouldRunCatchUpRefresh(
                nowMs = now,
                lastAutoRefreshAtMs = now - interval,
                intervalMs = interval,
                skippedWhileScreenOff = false
            )
        )
        // Backwards clock shift does not trigger spurious refresh
        assertFalse(
            MiniAppWidgetProvider.shouldRunCatchUpRefresh(
                nowMs = now,
                lastAutoRefreshAtMs = now + 60_000L,
                intervalMs = interval,
                skippedWhileScreenOff = false
            )
        )
    }
}
