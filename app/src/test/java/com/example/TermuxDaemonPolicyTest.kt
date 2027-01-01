package com.example

import com.example.bridge.DaemonControlPolicy
import com.example.bridge.DaemonKeepAliveState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TermuxDaemonPolicyTest {

    @Test
    fun stoppedDaemonNeverHoldsKeepAlive() {
        val state = DaemonKeepAliveState(
            isRunning = false,
            isConnected = true,
            activeJobs = 2,
            lastActivityMs = 1_000L,
            lastActiveJobMs = 1_000L
        )
        assertFalse(DaemonControlPolicy.shouldHoldKeepAlive(state, 1_500L))
        assertEquals(0L, DaemonControlPolicy.nextCheckDelayMs(state, 1_500L))
    }

    @Test
    fun activeJobHoldsUntilIdleTimeoutWhenConnected() {
        val start = 10_000L
        val state = DaemonKeepAliveState(
            isRunning = true,
            isConnected = true,
            activeJobs = 1,
            lastActivityMs = start,
            lastActiveJobMs = start
        )
        assertTrue(DaemonControlPolicy.shouldHoldKeepAlive(state, start + 15_000L))
        assertTrue(DaemonControlPolicy.shouldHoldKeepAlive(state, start + 44_999L))
        assertFalse(DaemonControlPolicy.shouldHoldKeepAlive(state, start + DaemonControlPolicy.IDLE_RELEASE_TIMEOUT_MS))
    }

    @Test
    fun disconnectedActiveJobHoldsDuringGraceWindowThenReleases() {
        val start = 50_000L
        val state = DaemonKeepAliveState(
            isRunning = true,
            isConnected = false,
            activeJobs = 1,
            lastActivityMs = start,
            lastActiveJobMs = start
        )
        assertTrue(DaemonControlPolicy.shouldHoldKeepAlive(state, start + 5_000L))
        assertFalse(DaemonControlPolicy.shouldHoldKeepAlive(state, start + DaemonControlPolicy.DISCONNECT_GRACE_MS))
    }

    @Test
    fun completedJobRelaxesAfterShortGraceWindow() {
        val jobAt = 20_000L
        val pingDoneAt = 25_000L
        val state = DaemonKeepAliveState(
            isRunning = true,
            isConnected = true,
            activeJobs = 0,
            lastActivityMs = pingDoneAt,
            lastActiveJobMs = jobAt
        )
        assertTrue(DaemonControlPolicy.shouldHoldKeepAlive(state, pingDoneAt + 2_000L))
        assertFalse(
            DaemonControlPolicy.shouldHoldKeepAlive(
                state,
                pingDoneAt + DaemonControlPolicy.JOB_DONE_GRACE_MS
            )
        )
    }

    @Test
    fun nextCheckDelayIsBoundedAndPositiveWhileHeld() {
        val start = 100_000L
        val state = DaemonKeepAliveState(
            isRunning = true,
            isConnected = true,
            activeJobs = 1,
            lastActivityMs = start,
            lastActiveJobMs = start
        )
        val delay = DaemonControlPolicy.nextCheckDelayMs(state, start + 10_000L)
        assertEquals(DaemonControlPolicy.IDLE_RELEASE_TIMEOUT_MS - 10_000L, delay)

        val minDelay = DaemonControlPolicy.nextCheckDelayMs(
            state,
            start + DaemonControlPolicy.IDLE_RELEASE_TIMEOUT_MS - 10L
        )
        assertEquals(500L, minDelay)
    }
}
