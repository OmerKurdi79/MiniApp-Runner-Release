package com.example.util

import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.util.Log
import java.util.Locale

/**
 * Shared, hardened parser for external URIs and `intent:` URIs used by WebView
 * navigation, `openExternalUrl`, and native widget hotspot PendingIntents.
 */
object ExternalIntentHelper {
    private const val TAG = "ExternalIntentHelper"

    private val BLOCKED_SCHEMES = setOf("file", "javascript", "data", "blob")

    private val SAFE_ALARM_CLOCK_ACTIONS = setOf(
        AlarmClock.ACTION_SHOW_ALARMS,
        AlarmClock.ACTION_SHOW_TIMERS,
        AlarmClock.ACTION_SET_ALARM
    )

    private const val URI_GRANT_FLAGS_MASK =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    fun isBlockedScheme(scheme: String?): Boolean {
        val norm = scheme?.trim()?.lowercase(Locale.US).orEmpty()
        return norm in BLOCKED_SCHEMES
    }

    fun isSafeAlarmClockAction(action: String?): Boolean {
        return action != null && action in SAFE_ALARM_CLOCK_ACTIONS
    }

    fun isSafeSettingsAction(action: String?): Boolean {
        if (action == null || !action.startsWith("android.settings.")) return false
        val suffix = action.removePrefix("android.settings.")
        return suffix.isNotEmpty() && suffix.all { it.isLetterOrDigit() || it == '_' || it == '.' }
    }

    /**
     * Keeps `CATEGORY_BROWSABLE` on all parsed `intent:` URIs except a narrow allowlist
     * of standard AlarmClock and `android.settings.*` actions with no data URI, because
     * Clock and Settings activities commonly omit `CATEGORY_BROWSABLE`.
     */
    fun shouldAddBrowsableCategory(action: String?, dataScheme: String?): Boolean {
        if (!dataScheme.isNullOrBlank()) return true
        return !isSafeAlarmClockAction(action) && !isSafeSettingsAction(action)
    }

    /**
     * Parses an external URL or `intent:` URI into a hardened activity [Intent].
     * Always blocks raw `file://` (and `javascript:`, `data:`, `blob:`) schemes,
     * clears `component`, `selector`, and `clipData`, strips URI grant flags,
     * and applies `CATEGORY_BROWSABLE` except for the narrow AlarmClock allowlist.
     */
    fun buildExternalIntent(rawUrl: String?, explicitPackage: String? = null): Intent? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null

        val uri = try {
            Uri.parse(trimmed)
        } catch (e: Exception) {
            Log.w(TAG, "Invalid external URI: $trimmed", e)
            return null
        }

        val scheme = uri.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme.isEmpty() || isBlockedScheme(scheme)) {
            Log.w(TAG, "Blocked external URI scheme: $scheme")
            return null
        }

        val intent = if (scheme == "intent") {
            try {
                val parsed = Intent.parseUri(trimmed, Intent.URI_INTENT_SCHEME)
                val dataScheme = parsed.data?.scheme
                if (isBlockedScheme(dataScheme)) {
                    Log.w(TAG, "Blocked intent: URI targeting scheme: $dataScheme")
                    return null
                }
                parsed.component = null
                parsed.selector = null
                parsed.clipData = null
                parsed.flags = parsed.flags and URI_GRANT_FLAGS_MASK.inv()
                if (shouldAddBrowsableCategory(parsed.action, dataScheme)) {
                    parsed.addCategory(Intent.CATEGORY_BROWSABLE)
                }
                parsed
            } catch (e: Exception) {
                Log.w(TAG, "Failed parsing intent: URI: $trimmed", e)
                return null
            }
        } else {
            Intent(Intent.ACTION_VIEW, uri)
        }

        val pkg = explicitPackage?.trim()?.takeIf { it.isNotEmpty() }
        if (pkg != null) {
            intent.setPackage(pkg)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }
}
