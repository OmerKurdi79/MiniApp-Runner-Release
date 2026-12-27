package com.example.util

import android.app.UiModeManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.MutedSage

val LocalIsAndroidTv = staticCompositionLocalOf { false }

fun isAndroidTv(context: Context): Boolean {
    return try {
        val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
        uiModeManager?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    } catch (_: Exception) {
        false
    }
}

/**
 * Safely launches Android Settings screens on phones and stripped Android TV ROMs.
 * Tries each candidate intent in order, falls back to app details settings, and shows
 * a short Toast if no matching screen exists on the device.
 */
fun openSettingsSafely(
    context: Context,
    candidates: List<Intent>,
    unavailableMessage: String = "This device doesn't expose that settings screen (grant via ADB/Shizuku)."
): Boolean {
    val allCandidates = candidates + Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}")
    )
    for (intent in allCandidates) {
        try {
            if (context !is android.app.Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return true
        } catch (_: Exception) {
            // Try next fallback
        }
    }
    val showToast = {
        try {
            Toast.makeText(context.applicationContext, unavailableMessage, Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
        }
    }
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
        showToast()
    } else {
        android.os.Handler(android.os.Looper.getMainLooper()).post(showToast)
    }
    return false
}

/**
 * Draws a crisp focus ring when navigating with a D-pad remote on Android TV.
 * Strict no-op on phones/tablets.
 */
fun Modifier.tvFocusHighlight(
    cornerRadius: Dp = 12.dp,
    focusColor: Color = MutedSage
): Modifier = composed {
    if (!LocalIsAndroidTv.current) return@composed this
    var focused by remember { mutableStateOf(false) }
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    this
        .onFocusChanged { focused = it.isFocused }
        .then(
            if (focused) Modifier.border(2.5.dp, focusColor, shape)
            else Modifier
        )
}

/**
 * Keeps text fields read-only while scrolling/navigating with a D-pad on Android TV so the
 * soft keyboard never pops up until the user explicitly presses OK/Enter on the field.
 * Strict no-op on phones/tablets.
 */
class TvTextEditState(val isTv: Boolean) {
    var isEditing by mutableStateOf(false)
        internal set

    val readOnly: Boolean
        get() = isTv && !isEditing

    fun startEditing() {
        if (isTv) isEditing = true
    }

    fun stopEditing() {
        if (isTv) isEditing = false
    }
}

@Composable
fun rememberTvTextEditState(): TvTextEditState {
    val isTv = rememberIsAndroidTv()
    val state = remember(isTv) { TvTextEditState(isTv) }
    val keyboardController = LocalSoftwareKeyboardController.current
    var wasEditing by remember(isTv) { mutableStateOf(false) }

    if (isTv) {
        LaunchedEffect(state.isEditing) {
            if (state.isEditing) {
                wasEditing = true
                // Wait one frame so readOnly=false commits before requesting the IME.
                withFrameNanos { }
                keyboardController?.show()
            } else if (wasEditing) {
                wasEditing = false
                keyboardController?.hide()
            }
        }
    }

    return state
}

/**
 * Intercepts OK/Enter on Android TV when [state] is not yet editing so the field enters edit mode
 * and opens the keyboard only on explicit user confirmation, resetting when focus leaves.
 * Strict no-op on phones/tablets.
 */
fun Modifier.tvKeyboardGate(state: TvTextEditState): Modifier {
    if (!state.isTv) return this
    return this
        .onFocusChanged { focusState ->
            if (!focusState.isFocused && state.isEditing) {
                state.stopEditing()
            }
        }
        .onPreviewKeyEvent { event ->
            if (!state.isEditing &&
                (event.key == Key.Enter ||
                    event.key == Key.NumPadEnter ||
                    event.key == Key.DirectionCenter)
            ) {
                if (event.type == KeyEventType.KeyUp) {
                    state.startEditing()
                }
                true
            } else {
                false
            }
        }
}

/**
 * Allows Android TV D-pad Up/Down presses to move cleanly out of single-line text fields
 * without dropping focus outside the current dialog/sheet. Uses explicit target
 * [FocusRequester]s when provided, falling back to geometric direction then Next/Previous.
 * Never calls clearFocus(), and does not intercept Enter/OK so OK still opens the keyboard.
 * Strict no-op on phones/tablets.
 */
fun Modifier.tvDpadEscape(
    enabled: Boolean,
    focusManager: FocusManager,
    downFocusRequester: FocusRequester? = null,
    upFocusRequester: FocusRequester? = null
): Modifier {
    if (!enabled) return this
    return this.onPreviewKeyEvent { event ->
        if (event.type == KeyEventType.KeyDown) {
            when (event.key) {
                Key.DirectionDown -> {
                    val requested = downFocusRequester != null &&
                        runCatching { downFocusRequester.requestFocus() }.isSuccess
                    if (!requested) {
                        focusManager.moveFocus(FocusDirection.Down) ||
                            focusManager.moveFocus(FocusDirection.Next)
                    }
                    true
                }
                Key.DirectionUp -> {
                    val requested = upFocusRequester != null &&
                        runCatching { upFocusRequester.requestFocus() }.isSuccess
                    if (!requested) {
                        focusManager.moveFocus(FocusDirection.Up) ||
                            focusManager.moveFocus(FocusDirection.Previous)
                    }
                    true
                }
                else -> false
            }
        } else {
            false
        }
    }
}

@Composable
fun rememberIsAndroidTv(): Boolean = LocalIsAndroidTv.current

/**
 * Computes TV-friendly grid columns for 16:9 screens while staying single-column on compact widths.
 */
internal fun tvGridColumnCount(maxWidthDp: Float): Int = when {
    maxWidthDp >= 960f -> 3
    maxWidthDp >= 600f -> 2
    else -> 1
}
