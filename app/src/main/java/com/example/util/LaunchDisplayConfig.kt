package com.example.util

import android.content.Context
import android.content.SharedPreferences

/**
 * Granular visibility preferences for MiniApp Runner chrome and system bars on normal launches.
 * Explicit video / immersive fullscreen always overrides these settings to fill 100% edge-to-edge.
 */
data class LaunchDisplayConfig(
    val hideRunnerToolbar: Boolean = false,
    val hideStatusBar: Boolean = false,
    val hideNavigationBar: Boolean = false
) {
    val anyHidden: Boolean
        get() = hideRunnerToolbar || hideStatusBar || hideNavigationBar

    val allHidden: Boolean
        get() = hideRunnerToolbar && hideStatusBar && hideNavigationBar

    val hiddenCount: Int
        get() = (if (hideRunnerToolbar) 1 else 0) +
            (if (hideStatusBar) 1 else 0) +
            (if (hideNavigationBar) 1 else 0)

    fun summaryLabel(): String = when {
        allHidden -> "All hidden (Full Immersive)"
        !anyHidden -> "All visible (Standard)"
        hiddenCount == 1 && hideRunnerToolbar -> "Runner toolbar hidden"
        hiddenCount == 1 && hideStatusBar -> "Status bar hidden"
        hiddenCount == 1 && hideNavigationBar -> "Navigation bar hidden"
        else -> "$hiddenCount of 3 bars hidden"
    }

    companion object {
        const val PREFS_NAME = "miniapp_runner_prefs"
        const val KEY_LEGACY_OPEN_IN_FULLSCREEN = "open_in_fullscreen"
        const val KEY_HIDE_RUNNER_TOOLBAR = "hide_runner_toolbar"
        const val KEY_HIDE_STATUS_BAR = "hide_status_bar"
        const val KEY_HIDE_NAVIGATION_BAR = "hide_navigation_bar"

        fun load(prefs: SharedPreferences): LaunchDisplayConfig {
            val legacyFullscreen = prefs.getBoolean(KEY_LEGACY_OPEN_IN_FULLSCREEN, false)
            return LaunchDisplayConfig(
                hideRunnerToolbar = if (prefs.contains(KEY_HIDE_RUNNER_TOOLBAR)) {
                    prefs.getBoolean(KEY_HIDE_RUNNER_TOOLBAR, false)
                } else {
                    legacyFullscreen
                },
                hideStatusBar = if (prefs.contains(KEY_HIDE_STATUS_BAR)) {
                    prefs.getBoolean(KEY_HIDE_STATUS_BAR, false)
                } else {
                    legacyFullscreen
                },
                hideNavigationBar = if (prefs.contains(KEY_HIDE_NAVIGATION_BAR)) {
                    prefs.getBoolean(KEY_HIDE_NAVIGATION_BAR, false)
                } else {
                    legacyFullscreen
                }
            )
        }

        fun load(context: Context): LaunchDisplayConfig {
            return load(context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE))
        }

        fun save(prefs: SharedPreferences, config: LaunchDisplayConfig) {
            prefs.edit()
                .putBoolean(KEY_HIDE_RUNNER_TOOLBAR, config.hideRunnerToolbar)
                .putBoolean(KEY_HIDE_STATUS_BAR, config.hideStatusBar)
                .putBoolean(KEY_HIDE_NAVIGATION_BAR, config.hideNavigationBar)
                .putBoolean(KEY_LEGACY_OPEN_IN_FULLSCREEN, config.allHidden)
                .apply()
        }
    }
}
