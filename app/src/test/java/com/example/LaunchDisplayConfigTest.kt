package com.example

import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.example.util.LaunchDisplayConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LaunchDisplayConfigTest {

    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences(LaunchDisplayConfig.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
    }

    @Test
    fun `default config has all bars visible`() {
        val config = LaunchDisplayConfig.load(prefs)
        assertFalse(config.hideRunnerToolbar)
        assertFalse(config.hideStatusBar)
        assertFalse(config.hideNavigationBar)
        assertFalse(config.anyHidden)
        assertFalse(config.allHidden)
        assertEquals(0, config.hiddenCount)
        assertEquals("All visible (Standard)", config.summaryLabel())
    }

    @Test
    fun `legacy open_in_fullscreen true migrates to all three hidden`() {
        prefs.edit()
            .putBoolean(LaunchDisplayConfig.KEY_LEGACY_OPEN_IN_FULLSCREEN, true)
            .commit()

        val config = LaunchDisplayConfig.load(prefs)
        assertTrue(config.hideRunnerToolbar)
        assertTrue(config.hideStatusBar)
        assertTrue(config.hideNavigationBar)
        assertTrue(config.anyHidden)
        assertTrue(config.allHidden)
        assertEquals(3, config.hiddenCount)
        assertEquals("All hidden (Full Immersive)", config.summaryLabel())
    }

    @Test
    fun `explicit individual keys override legacy open_in_fullscreen`() {
        prefs.edit()
            .putBoolean(LaunchDisplayConfig.KEY_LEGACY_OPEN_IN_FULLSCREEN, true)
            .putBoolean(LaunchDisplayConfig.KEY_HIDE_RUNNER_TOOLBAR, true)
            .putBoolean(LaunchDisplayConfig.KEY_HIDE_STATUS_BAR, false)
            .putBoolean(LaunchDisplayConfig.KEY_HIDE_NAVIGATION_BAR, false)
            .commit()

        val config = LaunchDisplayConfig.load(prefs)
        assertTrue(config.hideRunnerToolbar)
        assertFalse(config.hideStatusBar)
        assertFalse(config.hideNavigationBar)
        assertTrue(config.anyHidden)
        assertFalse(config.allHidden)
        assertEquals(1, config.hiddenCount)
        assertEquals("Runner toolbar hidden", config.summaryLabel())
    }

    @Test
    fun `save writes all explicit keys and syncs legacy flag to allHidden`() {
        val partial = LaunchDisplayConfig(
            hideRunnerToolbar = true,
            hideStatusBar = false,
            hideNavigationBar = true
        )
        LaunchDisplayConfig.save(prefs, partial)

        assertTrue(prefs.getBoolean(LaunchDisplayConfig.KEY_HIDE_RUNNER_TOOLBAR, false))
        assertFalse(prefs.getBoolean(LaunchDisplayConfig.KEY_HIDE_STATUS_BAR, true))
        assertTrue(prefs.getBoolean(LaunchDisplayConfig.KEY_HIDE_NAVIGATION_BAR, false))
        assertFalse(prefs.getBoolean(LaunchDisplayConfig.KEY_LEGACY_OPEN_IN_FULLSCREEN, true))

        val loadedPartial = LaunchDisplayConfig.load(prefs)
        assertEquals(partial, loadedPartial)
        assertEquals("2 of 3 bars hidden", loadedPartial.summaryLabel())

        val allHidden = LaunchDisplayConfig(
            hideRunnerToolbar = true,
            hideStatusBar = true,
            hideNavigationBar = true
        )
        LaunchDisplayConfig.save(prefs, allHidden)

        assertTrue(prefs.getBoolean(LaunchDisplayConfig.KEY_LEGACY_OPEN_IN_FULLSCREEN, false))
        assertEquals(allHidden, LaunchDisplayConfig.load(prefs))
    }

    @Test
    fun `summary labels cover single bar states`() {
        assertEquals(
            "Runner toolbar hidden",
            LaunchDisplayConfig(hideRunnerToolbar = true).summaryLabel()
        )
        assertEquals(
            "Status bar hidden",
            LaunchDisplayConfig(hideStatusBar = true).summaryLabel()
        )
        assertEquals(
            "Navigation bar hidden",
            LaunchDisplayConfig(hideNavigationBar = true).summaryLabel()
        )
    }
}
