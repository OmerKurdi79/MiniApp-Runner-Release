package com.example.runner

import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Window system bar, display cutout, and brightness helpers extracted from [com.example.WebAppActivity].
 */
object RunnerChromeHelper {
    data class ChromeApplyState(
        val isImmersive: Boolean,
        val hideStatus: Boolean,
        val hideNav: Boolean
    )

    fun applyWindowChromeState(
        window: Window,
        anchorView: View,
        state: ChromeApplyState,
        previousState: ChromeApplyState?
    ) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val targetCutoutMode = if (state.isImmersive) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            }
            val attrs = window.attributes
            if (attrs.layoutInDisplayCutoutMode != targetCutoutMode) {
                attrs.layoutInDisplayCutoutMode = targetCutoutMode
                window.attributes = attrs
            }
        }

        val insetsController = WindowCompat.getInsetsController(window, anchorView)
        val hideMask = (if (state.hideStatus) WindowInsetsCompat.Type.statusBars() else 0) or
            (if (state.hideNav) WindowInsetsCompat.Type.navigationBars() else 0)
        // Only explicitly show bars that were previously hidden (or when showing everything).
        // Always invoke show() BEFORE hide() so OEM InsetsControllers / pre-R compat flags
        // do not cancel hide(navigationBars()) when statusBars remains visible.
        val showMask = when {
            hideMask == 0 -> WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars()
            else -> (if (!state.hideStatus && previousState?.hideStatus == true) WindowInsetsCompat.Type.statusBars() else 0) or
                (if (!state.hideNav && previousState?.hideNav == true) WindowInsetsCompat.Type.navigationBars() else 0)
        }

        if (showMask != 0) {
            insetsController.show(showMask)
        }
        if (hideMask != 0) {
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(hideMask)
        } else {
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        }
    }

    fun resetWindowBrightness(window: Window) {
        runCatching {
            val lp = window.attributes
            if (lp.screenBrightness != WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
        }
    }

    fun setKeepScreenOn(window: Window, enabled: Boolean) {
        runCatching {
            if (enabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }
}
