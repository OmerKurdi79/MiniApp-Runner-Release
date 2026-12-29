package com.example.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.SizeF
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import com.example.MainActivity
import com.example.R
import com.example.WebAppActivity
import com.example.bridge.HeadlessMiniAppRunner
import com.example.bridge.LiveMiniAppHostRegistry
import com.example.bridge.MiniAppActionPayload
import com.example.bridge.ShizukuBridge
import com.example.bridge.TermuxBridge
import com.example.scanner.DirectoryScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

data class WidgetConfig(
    val title: String = "MiniApp",
    val line1: String = "Ready",
    val line2: String = "",
    val line3: String = "",
    val status: String = "",
    val statusColor: String = "#00D2B4",
    val bgColor: String = "#0B1120",
    val bgGradientEnd: String = "#111827",
    val titleColor: String = "#94A3B8",
    val line1Color: String = "#FFFFFF",
    val line2Color: String = "#CBD5E1",
    val line3Color: String = "#64748B",
    val accentColor: String = "#00D2B4",
    val imagePath: String = "",
    val iconPath: String = "",
    val targetApp: String = "",
    val targetTitle: String = "",
    val buttonText: String = "",
    val buttonTargetApp: String = "",
    val termuxCommand: String = "",
    val shizukuCommand: String = "",
    val elementsJson: String = "",
    val hotspotsJson: String = "",
    val hotspotsStripJson: String = "",
    val hotspotsCompactJson: String = "",
    val liveOverlaysJson: String = "",
    val liveOverlaysStripJson: String = "",
    val liveOverlaysCompactJson: String = "",
    val canvasPath: String = "",
    val canvasData: String = "",
    val canvasStripPath: String = "",
    val canvasStripData: String = "",
    val canvasCompactPath: String = "",
    val canvasCompactData: String = "",
    val fullBleed: Boolean = true,
    val cornerRadiusDp: Float = -1f,
    val canvasScaleMode: String = "auto",
    val refreshIntervalMs: Long = 0L,
    val refreshActionId: String = "refresh",
    val refreshOnResize: Boolean = false,
    val nativeOnlyRefresh: Boolean = false
) {
    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("title", title)
            put("line1", line1)
            put("line2", line2)
            put("line3", line3)
            put("status", status)
            put("statusColor", statusColor)
            put("bgColor", bgColor)
            put("bgGradientEnd", bgGradientEnd)
            put("titleColor", titleColor)
            put("line1Color", line1Color)
            put("line2Color", line2Color)
            put("line3Color", line3Color)
            put("accentColor", accentColor)
            put("imagePath", imagePath)
            put("iconPath", iconPath)
            put("targetApp", targetApp)
            put("targetTitle", targetTitle)
            put("buttonText", buttonText)
            put("buttonTargetApp", buttonTargetApp)
            put("termuxCommand", termuxCommand)
            put("shizukuCommand", shizukuCommand)
            if (elementsJson.isNotBlank()) {
                try {
                    put("elements", JSONArray(elementsJson))
                } catch (_: Exception) {
                    put("elements", elementsJson)
                }
            }
            if (hotspotsJson.isNotBlank()) {
                try {
                    put("hotspots", JSONArray(hotspotsJson))
                } catch (_: Exception) {
                    put("hotspots", hotspotsJson)
                }
            }
            if (hotspotsStripJson.isNotBlank()) {
                try {
                    put("stripHotspots", JSONArray(hotspotsStripJson))
                } catch (_: Exception) {
                    put("stripHotspots", hotspotsStripJson)
                }
            }
            if (hotspotsCompactJson.isNotBlank()) {
                try {
                    put("compactHotspots", JSONArray(hotspotsCompactJson))
                } catch (_: Exception) {
                    put("compactHotspots", hotspotsCompactJson)
                }
            }
            if (liveOverlaysJson.isNotBlank()) {
                try {
                    put("liveOverlays", JSONArray(liveOverlaysJson))
                } catch (_: Exception) {
                    put("liveOverlays", liveOverlaysJson)
                }
            }
            if (liveOverlaysStripJson.isNotBlank()) {
                try {
                    put("stripLiveOverlays", JSONArray(liveOverlaysStripJson))
                } catch (_: Exception) {
                    put("stripLiveOverlays", liveOverlaysStripJson)
                }
            }
            if (liveOverlaysCompactJson.isNotBlank()) {
                try {
                    put("compactLiveOverlays", JSONArray(liveOverlaysCompactJson))
                } catch (_: Exception) {
                    put("compactLiveOverlays", liveOverlaysCompactJson)
                }
            }
            if (canvasPath.isNotBlank()) put("canvasPath", canvasPath)
            if (canvasData.isNotBlank()) put("canvasData", canvasData)
            if (canvasStripPath.isNotBlank()) put("stripCanvasPath", canvasStripPath)
            if (canvasStripData.isNotBlank()) put("stripCanvasData", canvasStripData)
            if (canvasCompactPath.isNotBlank()) put("compactCanvasPath", canvasCompactPath)
            if (canvasCompactData.isNotBlank()) put("compactCanvasData", canvasCompactData)
            put("fullBleed", fullBleed)
            if (cornerRadiusDp >= 0f) put("cornerRadiusDp", cornerRadiusDp.toDouble())
            if (canvasScaleMode.isNotBlank() && canvasScaleMode != "auto") put("canvasScaleMode", canvasScaleMode)
            if (refreshIntervalMs > 0L) put("refreshIntervalMs", refreshIntervalMs)
            if (refreshActionId.isNotBlank() && refreshActionId != "refresh") put("refreshActionId", refreshActionId)
            if (refreshOnResize) put("refreshOnResize", true)
            if (nativeOnlyRefresh) put("nativeOnlyRefresh", true)
        }
    }
}

open class MiniAppWidgetProvider : AppWidgetProvider() {

    companion object {
        private const val TAG = "MiniAppWidgetProvider"
        const val PREFS_NAME = "miniapp_widget_prefs"
        private const val KEY_CACHED_CONFIG = "cached_widget_config_json"

        const val ACTION_UPDATE_WIDGET = "com.omerkurdi.miniapprunner.UPDATE_WIDGET"
        const val ACTION_UPDATE_WIDGET_ALT1 = "com.omer.miniapprunner.UPDATE_WIDGET"
        private const val KEY_INTERNAL_TOKEN = "internal_widget_action_token"
        private const val EXTRA_INTERNAL_TOKEN = "extra_internal_widget_token"

        private fun getOrCreateInternalToken(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.getString(KEY_INTERNAL_TOKEN, null)?.takeIf { it.isNotBlank() }?.let { return it }
            val bytes = ByteArray(16)
            java.security.SecureRandom().nextBytes(bytes)
            val token = bytes.joinToString("") { "%02x".format(it) }
            prefs.edit().putString(KEY_INTERNAL_TOKEN, token).apply()
            return token
        }

        private fun isTrustedInternalIntent(context: Context, intent: Intent?): Boolean {
            if (intent == null) return false
            val supplied = intent.getStringExtra(EXTRA_INTERNAL_TOKEN).orEmpty()
            if (supplied.isBlank()) return false
            val expected = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_INTERNAL_TOKEN, null).orEmpty()
            return expected.isNotBlank() && java.security.MessageDigest.isEqual(
                supplied.toByteArray(Charsets.UTF_8),
                expected.toByteArray(Charsets.UTF_8)
            )
        }
        const val ACTION_UPDATE_WIDGET_ALT2 = "com.example.miniapprunner.UPDATE_WIDGET"
        const val ACTION_WIDGET_BUTTON = "com.omer.miniapprunner.WIDGET_BUTTON_ACTION"
        const val ACTION_WIDGET_HOTSPOT = "com.omer.miniapprunner.WIDGET_HOTSPOT_ACTION"
        const val ACTION_WIDGET_AUTO_REFRESH = "com.omer.miniapprunner.WIDGET_AUTO_REFRESH"
        const val ACTION_WIDGET_PINNED = "com.omer.miniapprunner.WIDGET_PINNED"
        const val EXTRA_MANUAL_REFRESH = "extra_manual_refresh"
        const val MIN_AUTO_REFRESH_MS = 60_000L
        internal const val CATCH_UP_RETRY_MS = 5 * 60_000L
        private const val KEY_AUTO_REFRESH_APPS = "widget_auto_refresh_apps"
        private const val KEY_AUTO_REFRESH_INTERVAL_PREFIX = "widget_auto_refresh_ms_"
        private const val KEY_AUTO_REFRESH_LAST_AT_PREFIX = "widget_auto_refresh_last_at_"
        private const val KEY_AUTO_REFRESH_SKIPPED_PREFIX = "widget_auto_refresh_skipped_"
        private val autoRefreshLock = Any()

        internal fun computeNextAutoRefreshDelayMs(
            intervalMs: Long,
            skippedWhileScreenOff: Boolean
        ): Long {
            val safeInterval = intervalMs.coerceAtLeast(MIN_AUTO_REFRESH_MS)
            return if (skippedWhileScreenOff) minOf(safeInterval, CATCH_UP_RETRY_MS) else safeInterval
        }

        internal fun shouldRunCatchUpRefresh(
            nowMs: Long,
            lastAutoRefreshAtMs: Long,
            intervalMs: Long,
            skippedWhileScreenOff: Boolean
        ): Boolean {
            if (intervalMs < MIN_AUTO_REFRESH_MS) return false
            if (skippedWhileScreenOff) return true
            if (lastAutoRefreshAtMs <= 0L) return false
            return (nowMs - lastAutoRefreshAtMs) >= intervalMs
        }

        const val KEY_PENDING_PIN_APP = "pending_pinned_app"
        const val KEY_PENDING_PIN_CONFIG = "pending_pinned_config"
        const val KEY_PENDING_PIN_TIME = "pending_pinned_time"

        val DEFAULT_WIDGET_DIR: File
            get() = File(DirectoryScanner.BASE_DIR, "widgets")

        val DEFAULT_CONFIG_FILE: File
            get() = File(DEFAULT_WIDGET_DIR, "config.json")

        fun ensureDefaultConfigFileExists() {
            try {
                val dir = DEFAULT_WIDGET_DIR
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                val file = DEFAULT_CONFIG_FILE
                if (!file.exists()) {
                    val sampleConfig = WidgetConfig(
                        title = "MiniApp",
                        line1 = "Ready",
                        line2 = "Tap to open or update via widget.json / canvas.png",
                        status = "LIVE"
                    )
                    file.writeText(sampleConfig.toJson().toString(2), Charsets.UTF_8)
                }
            } catch (e: Exception) {
                Log.d(TAG, "Skipping default widget config creation: ${e.message}")
            }
        }

        fun loadMergedConfig(context: Context, intent: Intent? = null): WidgetConfig {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ensureDefaultConfigFileExists()

            val json = try {
                val cached = prefs.getString(KEY_CACHED_CONFIG, null)
                if (!cached.isNullOrBlank()) JSONObject(cached) else JSONObject()
            } catch (_: Exception) {
                JSONObject()
            }

            val customConfigPath = if (isTrustedInternalIntent(context, intent)) {
                intent?.getStringExtra("configPath")
            } else {
                null
            }
            val configFile = if (!customConfigPath.isNullOrBlank()) {
                File(customConfigPath)
            } else {
                DEFAULT_CONFIG_FILE
            }

            if (configFile.exists() && configFile.canRead()) {
                try {
                    val fileContent = configFile.readText(Charsets.UTF_8).trim()
                    if (fileContent.startsWith("{")) {
                        val fileJson = JSONObject(fileContent)
                        val keys = fileJson.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            json.put(k, fileJson.opt(k))
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed reading widget config file: ${configFile.absolutePath}", e)
                }
            }

            val mergedJson = mergeIntentIntoJson(json, intent)
            val config = parseWidgetConfig(mergedJson.first)

            prefs.edit().putString(KEY_CACHED_CONFIG, config.toJson().toString()).apply()
            if (mergedJson.second) {
                try {
                    DEFAULT_WIDGET_DIR.mkdirs()
                    DEFAULT_CONFIG_FILE.writeText(config.toJson().toString(2), Charsets.UTF_8)
                } catch (e: Exception) {
                    Log.d(TAG, "Could not write back config.json: ${e.message}")
                }
            }

            return config
        }

        private fun mergeIntentIntoJson(baseJson: JSONObject, intent: Intent?): Pair<JSONObject, Boolean> {
            if (intent == null) return Pair(baseJson, false)
            var hasIntentOverrides = false

            val rawJsonExtra = intent.getStringExtra("json") ?: intent.getStringExtra("config")
            if (!rawJsonExtra.isNullOrBlank()) {
                try {
                    val trimmed = rawJsonExtra.trim()
                    if (trimmed.startsWith("{")) {
                        val parsedExtra = JSONObject(trimmed)
                        val keys = parsedExtra.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            baseJson.put(k, parsedExtra.opt(k))
                        }
                        hasIntentOverrides = true
                    } else if (trimmed.startsWith("[")) {
                        baseJson.put("elements", JSONArray(trimmed))
                        hasIntentOverrides = true
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Invalid json extra in UPDATE_WIDGET", e)
                }
            }

            fun copyExtra(targetKey: String, vararg extraKeys: String) {
                for (ek in extraKeys) {
                    if (intent.hasExtra(ek)) {
                        val v = intent.getStringExtra(ek)
                        if (v != null) {
                            baseJson.put(targetKey, v)
                            hasIntentOverrides = true
                            break
                        }
                    }
                }
            }

            copyExtra("title", "title", "header", "name")
            copyExtra("line1", "line1", "text", "subtitle", "value", "primaryText")
            copyExtra("line2", "line2", "body", "description", "secondaryText", "subtext")
            copyExtra("line3", "line3", "footer", "timestamp", "caption")
            copyExtra("status", "status", "badge", "state")
            copyExtra("statusColor", "statusColor", "badgeColor", "dotColor")
            copyExtra("bgColor", "bgColor", "backgroundColor", "background")
            copyExtra("bgGradientEnd", "bgGradientEnd", "gradientEnd")
            copyExtra("titleColor", "titleColor", "textColor", "color")
            copyExtra("line1Color", "line1Color", "textColor")
            copyExtra("line2Color", "line2Color")
            copyExtra("line3Color", "line3Color")
            copyExtra("accentColor", "accentColor")
            copyExtra("imagePath", "imagePath", "image", "bitmapPath", "graphicPath")
            copyExtra("iconPath", "iconPath", "icon")
            copyExtra("targetApp", "targetApp", "appPath", "url", "deepLink", "folder")
            copyExtra("targetTitle", "targetTitle", "appName")
            copyExtra("buttonText", "buttonText", "actionText", "btnText")
            copyExtra("buttonTargetApp", "buttonTargetApp", "buttonUrl")
            copyExtra("termuxCommand", "termuxCommand", "termux", "cmd")
            copyExtra("shizukuCommand", "shizukuCommand", "shizuku", "shell")
            copyExtra("elements", "elements", "layers", "draw")
            copyExtra("hotspots", "hotspots", "actions")
            copyExtra("stripHotspots", "stripHotspots", "hotspotsStrip")
            copyExtra("compactHotspots", "compactHotspots", "hotspotsCompact")
            copyExtra("liveOverlays", "liveOverlays", "liveClocks")
            copyExtra("stripLiveOverlays", "stripLiveOverlays", "liveOverlaysStrip")
            copyExtra("compactLiveOverlays", "compactLiveOverlays", "liveOverlaysCompact")
            copyExtra("canvasPath", "canvasPath", "canvasFile")
            copyExtra("canvasData", "canvasData", "canvas", "base64Canvas")
            copyExtra("stripCanvasPath", "stripCanvasPath", "canvasStripPath")
            copyExtra("stripCanvasData", "stripCanvasData", "canvasStripData")
            copyExtra("compactCanvasPath", "compactCanvasPath", "canvasCompactPath")
            copyExtra("compactCanvasData", "compactCanvasData", "canvasCompactData")
            copyExtra("canvasScaleMode", "canvasScaleMode", "scaleMode")
            copyExtra("refreshActionId", "refreshActionId")

            if (intent.hasExtra("fullBleed")) {
                baseJson.put("fullBleed", intent.getBooleanExtra("fullBleed", true))
                hasIntentOverrides = true
            }
            if (intent.hasExtra("cornerRadiusDp")) {
                baseJson.put("cornerRadiusDp", intent.getDoubleExtra("cornerRadiusDp", -1.0))
                hasIntentOverrides = true
            }
            if (intent.hasExtra("refreshIntervalMs")) {
                baseJson.put("refreshIntervalMs", intent.getLongExtra("refreshIntervalMs", 0L))
                hasIntentOverrides = true
            }
            if (intent.hasExtra("refreshOnResize")) {
                baseJson.put("refreshOnResize", intent.getBooleanExtra("refreshOnResize", false))
                hasIntentOverrides = true
            }
            if (intent.hasExtra("nativeOnlyRefresh")) {
                baseJson.put("nativeOnlyRefresh", intent.getBooleanExtra("nativeOnlyRefresh", false))
                hasIntentOverrides = true
            }

            return Pair(baseJson, hasIntentOverrides)
        }

        fun parseWidgetConfig(json: JSONObject): WidgetConfig {
            val elementsRaw = json.opt("elements") ?: json.opt("layers") ?: json.opt("draw")
            val elementsStr = when (elementsRaw) {
                is JSONArray -> elementsRaw.toString()
                is String -> elementsRaw
                else -> ""
            }

            val hotspotsRaw = json.opt("hotspots") ?: json.opt("actions")
            val hotspotsStr = when (hotspotsRaw) {
                is JSONArray -> hotspotsRaw.toString()
                is String -> hotspotsRaw
                else -> ""
            }

            val stripHotspotsRaw = json.opt("stripHotspots") ?: json.opt("hotspotsStrip")
            val stripHotspotsStr = when (stripHotspotsRaw) {
                is JSONArray -> stripHotspotsRaw.toString()
                is String -> stripHotspotsRaw
                else -> ""
            }

            val compactHotspotsRaw = json.opt("compactHotspots") ?: json.opt("hotspotsCompact")
            val compactHotspotsStr = when (compactHotspotsRaw) {
                is JSONArray -> compactHotspotsRaw.toString()
                is String -> compactHotspotsRaw
                else -> ""
            }

            val liveOverlaysRaw = json.opt("liveOverlays") ?: json.opt("liveClocks")
            val liveOverlaysStr = when (liveOverlaysRaw) {
                is JSONArray -> liveOverlaysRaw.toString()
                is String -> liveOverlaysRaw
                else -> ""
            }

            val stripLiveOverlaysRaw = json.opt("stripLiveOverlays") ?: json.opt("liveOverlaysStrip")
            val stripLiveOverlaysStr = when (stripLiveOverlaysRaw) {
                is JSONArray -> stripLiveOverlaysRaw.toString()
                is String -> stripLiveOverlaysRaw
                else -> ""
            }

            val compactLiveOverlaysRaw = json.opt("compactLiveOverlays") ?: json.opt("liveOverlaysCompact")
            val compactLiveOverlaysStr = when (compactLiveOverlaysRaw) {
                is JSONArray -> compactLiveOverlaysRaw.toString()
                is String -> compactLiveOverlaysRaw
                else -> ""
            }

            val rawCorner = if (json.has("cornerRadiusDp") && !json.isNull("cornerRadiusDp")) {
                json.optDouble("cornerRadiusDp", -1.0).toFloat()
            } else {
                -1f
            }
            val safeCorner = if (rawCorner.isFinite()) rawCorner else -1f

            val rawInterval = json.optLong("refreshIntervalMs", 0L)
            val safeInterval = if (rawInterval > 0L) rawInterval.coerceAtLeast(MIN_AUTO_REFRESH_MS) else 0L

            return WidgetConfig(
                title = json.optString("title", "MiniApp").ifBlank { "MiniApp" },
                line1 = json.optString("line1", json.optString("text", "")),
                line2 = json.optString("line2", json.optString("body", "")),
                line3 = json.optString("line3", json.optString("footer", "")),
                status = json.optString("status", ""),
                statusColor = json.optString("statusColor", "#00D2B4"),
                bgColor = json.optString("bgColor", "#0B1120"),
                bgGradientEnd = json.optString("bgGradientEnd", "#111827"),
                titleColor = json.optString("titleColor", "#94A3B8"),
                line1Color = json.optString("line1Color", "#FFFFFF"),
                line2Color = json.optString("line2Color", "#CBD5E1"),
                line3Color = json.optString("line3Color", "#64748B"),
                accentColor = json.optString("accentColor", "#00D2B4"),
                imagePath = json.optString("imagePath", json.optString("image", "")),
                iconPath = json.optString("iconPath", json.optString("icon", "")),
                targetApp = json.optString("targetApp", json.optString("appPath", "")),
                targetTitle = json.optString("targetTitle", ""),
                buttonText = json.optString("buttonText", ""),
                buttonTargetApp = json.optString("buttonTargetApp", ""),
                termuxCommand = json.optString("termuxCommand", ""),
                shizukuCommand = json.optString("shizukuCommand", ""),
                elementsJson = elementsStr,
                hotspotsJson = hotspotsStr,
                hotspotsStripJson = stripHotspotsStr,
                hotspotsCompactJson = compactHotspotsStr,
                liveOverlaysJson = liveOverlaysStr,
                liveOverlaysStripJson = stripLiveOverlaysStr,
                liveOverlaysCompactJson = compactLiveOverlaysStr,
                canvasPath = json.optString("canvasPath", json.optString("canvasFile", "")),
                canvasData = json.optString("canvasData", json.optString("canvas", "")),
                canvasStripPath = json.optString("stripCanvasPath", json.optString("canvasStripPath", "")),
                canvasStripData = json.optString("stripCanvasData", json.optString("canvasStripData", "")),
                canvasCompactPath = json.optString("compactCanvasPath", json.optString("canvasCompactPath", "")),
                canvasCompactData = json.optString("compactCanvasData", json.optString("canvasCompactData", "")),
                fullBleed = json.optBoolean("fullBleed", true),
                cornerRadiusDp = safeCorner,
                canvasScaleMode = json.optString("canvasScaleMode", json.optString("scaleMode", "auto")).ifBlank { "auto" },
                refreshIntervalMs = safeInterval,
                refreshActionId = json.optString("refreshActionId", "refresh").ifBlank { "refresh" },
                refreshOnResize = json.optBoolean("refreshOnResize", false),
                nativeOnlyRefresh = json.optBoolean("nativeOnlyRefresh", false)
            )
        }

        fun loadConfigFromFile(configFile: File): WidgetConfig {
            return try {
                if (configFile.exists() && configFile.canRead()) {
                    val fileContent = configFile.readText(Charsets.UTF_8).trim()
                    if (fileContent.startsWith("{")) {
                        parseWidgetConfig(JSONObject(fileContent))
                    } else {
                        WidgetConfig()
                    }
                } else {
                    WidgetConfig()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed reading widget config file: ${configFile.absolutePath}", e)
                WidgetConfig()
            }
        }

        fun applyIntentOverrides(baseConfig: WidgetConfig, intent: Intent?): WidgetConfig {
            if (intent == null) return baseConfig
            val merged = mergeIntentIntoJson(baseConfig.toJson(), intent)
            return parseWidgetConfig(merged.first)
        }

        fun getConfigForAppFolder(
            context: Context,
            appFolder: String,
            intent: Intent? = null
        ): WidgetConfig {
            val runnerPrefs = context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            val rootDirPath = runnerPrefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
                ?: DirectoryScanner.DEFAULT_DIR.absolutePath
            val rootDir = File(rootDirPath)
            val appDir = File(rootDir, appFolder)

            val targetedApp = intent?.getStringExtra("targetApp")
                ?: intent?.getStringExtra("appName")
                ?: intent?.getStringExtra("appFolder")
            val matchesTarget = targetedApp.isNullOrBlank() || targetedApp.equals(appFolder, ignoreCase = true)

            val appWidgetFile = if (appDir.isDirectory) {
                File(appDir, "widget.json")
            } else {
                File(DEFAULT_WIDGET_DIR, "${appFolder}_widget.json")
            }

            if (appWidgetFile.exists() && appWidgetFile.canRead()) {
                var base = loadConfigFromFile(appWidgetFile)
                if (base.targetApp.isBlank()) {
                    val resolved = resolveTargetAppUrl(context, appFolder)
                    if (!resolved.isNullOrBlank()) {
                        base = base.copy(targetApp = resolved)
                    }
                }
                if (matchesTarget && intent != null) {
                    val updated = applyIntentOverrides(base, intent)
                    if (intent.extras != null && !intent.getBooleanExtra(EXTRA_MANUAL_REFRESH, false)) {
                        try {
                            appWidgetFile.parentFile?.mkdirs()
                            appWidgetFile.writeText(updated.toJson().toString(2), Charsets.UTF_8)
                        } catch (_: Exception) {}
                    }
                    return updated
                }
                return base
            }

            val resolvedUrl = resolveTargetAppUrl(context, appFolder).orEmpty()
            val displayTitle = appFolder.replace("_", " ").replace("-", " ")
                .split(" ")
                .filter { it.isNotEmpty() }
                .joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                .ifBlank { "MiniApp" }

            val fallback = WidgetConfig(
                title = displayTitle,
                line1 = displayTitle,
                line2 = "Tap to open",
                status = "READY",
                targetApp = resolvedUrl,
                targetTitle = displayTitle
            )
            return if (matchesTarget) applyIntentOverrides(fallback, intent) else fallback
        }

        fun getConfigForWidget(
            context: Context,
            appWidgetId: Int,
            intent: Intent? = null
        ): WidgetConfig {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val boundApp = prefs.getString("widget_app_$appWidgetId", null)
            if (!boundApp.isNullOrBlank()) {
                return getConfigForAppFolder(context, boundApp, intent)
            }

            // If intent specifies a targetApp and this widget is not yet bound, bind or render it
            val intentTarget = intent?.getStringExtra("targetApp")
                ?: intent?.getStringExtra("appFolder")
                ?: intent?.getStringExtra("appName")
            if (!intentTarget.isNullOrBlank()) {
                return getConfigForAppFolder(context, intentTarget, intent)
            }

            // Otherwise check if any MiniApp in the root directory has a canvas.png or widget.json
            val firstDiscoveredApp = findFirstConfiguredMiniAppFolder(context)
            if (!firstDiscoveredApp.isNullOrBlank()) {
                return getConfigForAppFolder(context, firstDiscoveredApp, intent)
            }

            return loadMergedConfig(context, intent)
        }

        private fun findFirstConfiguredMiniAppFolder(context: Context): String? {
            val runnerPrefs = context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            val rootDirPath = runnerPrefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
                ?: DirectoryScanner.DEFAULT_DIR.absolutePath
            val rootDir = File(rootDirPath)
            val children = rootDir.listFiles() ?: return null
            val ignored = setOf("widgets", "calculator", "notes", "api_lab", "sample_apps")

            // Prioritize folders with canvas.png or widget.json
            for (dir in children) {
                if (!dir.isDirectory || dir.name.startsWith(".") || ignored.contains(dir.name.lowercase(Locale.ROOT))) continue
                if (File(dir, "canvas.png").exists() || File(dir, "widget.png").exists() || File(dir, "widget.json").exists()) {
                    return dir.name
                }
            }
            for (dir in children) {
                if (!dir.isDirectory || dir.name.startsWith(".") || ignored.contains(dir.name.lowercase(Locale.ROOT))) continue
                if (File(dir, "index.html").exists()) {
                    return dir.name
                }
            }
            return null
        }

        /**
         * Pins a clean, dedicated single-app widget bound to the specified MiniApp.
         */
        fun classifyWidgetSlot(
            forceCompact: Boolean,
            forceStrip: Boolean,
            widthDp: Int,
            heightDp: Int
        ): String = when {
            forceCompact -> "compact"
            forceStrip -> "strip"
            widthDp < 150 || (heightDp < 85 && widthDp < 190) -> "compact"
            heightDp < 95 || widthDp.toFloat() / heightDp.coerceAtLeast(1).toFloat() >= 2.8f -> "strip"
            else -> "wide"
        }

        private fun isWidgetFromProvider(
            context: Context,
            appWidgetId: Int,
            providerClass: Class<*>
        ): Boolean {
            return try {
                val info = AppWidgetManager.getInstance(context).getAppWidgetInfo(appWidgetId)
                info?.provider?.className == providerClass.name
            } catch (_: Exception) {
                false
            }
        }

        fun pinAppWidget(
            context: Context,
            appNameOrPath: String,
            isCompact: Boolean = false,
            initialConfigJson: String? = null,
            slot: String? = null
        ): Boolean {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !appWidgetManager.isRequestPinAppWidgetSupported) {
                return false
            }

            val normalizedSlot = slot?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val providerComponent = ComponentName(
                context,
                when {
                    normalizedSlot == "compact" || (normalizedSlot.isEmpty() && isCompact) -> MiniAppCompactWidgetProvider::class.java
                    normalizedSlot == "strip" -> MiniAppStripWidgetProvider::class.java
                    else -> MiniAppWidgetProvider::class.java
                }
            )

            val runnerPrefs = context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            val rootDir = File(
                runnerPrefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
                    ?: DirectoryScanner.DEFAULT_DIR.absolutePath
            )
            val cleanApp = appNameOrPath.removePrefix("file://")
                .substringBefore("?")
                .substringBefore("#")
            val targetFile = File(cleanApp)
            val appFolder = if (cleanApp.isBlank()) {
                ""
            } else if (targetFile.isFile) {
                if (targetFile.name.equals("index.html", ignoreCase = true)) {
                    targetFile.parentFile?.name ?: ""
                } else {
                    targetFile.parentFile?.takeIf {
                        !it.absolutePath.equals(rootDir.absolutePath, ignoreCase = true)
                    }?.name ?: targetFile.nameWithoutExtension
                }
            } else {
                targetFile.name
            }

            val configPath = if (appFolder.isNotBlank()) {
                File(rootDir, "$appFolder/widget.json").absolutePath
            } else {
                DEFAULT_CONFIG_FILE.absolutePath
            }

            if (!initialConfigJson.isNullOrBlank() && appFolder.isNotBlank()) {
                try {
                    val configFile = File(configPath)
                    configFile.parentFile?.mkdirs()
                    configFile.writeText(initialConfigJson, Charsets.UTF_8)
                    WidgetCanvasEngine.invalidateCachesForApp(appFolder)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed writing initial widget config", e)
                }
            }

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .putString(KEY_PENDING_PIN_APP, appFolder)
                .putString(KEY_PENDING_PIN_CONFIG, configPath)
                .putLong(KEY_PENDING_PIN_TIME, System.currentTimeMillis())
                .apply()

            val callbackIntent = Intent(context, MiniAppWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_PINNED
                putExtra("boundApp", appFolder)
                putExtra("boundConfigPath", configPath)
            }

            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }

            val successPendingIntent = PendingIntent.getBroadcast(
                context,
                System.currentTimeMillis().toInt(),
                callbackIntent,
                flags
            )

            return appWidgetManager.requestPinAppWidget(providerComponent, null, successPendingIntent)
        }

        fun updateAllWidgets(
            context: Context,
            intent: Intent? = null,
            onlyAppFolder: String? = null,
            onlyWidgetId: Int = -1
        ) {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val filterApp = onlyAppFolder?.trim().orEmpty()

            val fullIds = appWidgetManager.getAppWidgetIds(
                ComponentName(context, MiniAppWidgetProvider::class.java)
            )
            for (id in fullIds) {
                if (onlyWidgetId >= 0 && id != onlyWidgetId) continue
                if (filterApp.isNotBlank()) {
                    val bound = prefs.getString("widget_app_$id", null)
                    if (bound != null && !bound.equals(filterApp, ignoreCase = true)) continue
                }
                val options = appWidgetManager.getAppWidgetOptions(id)
                val config = getConfigForWidget(context, id, intent)
                updateSingleWidget(
                    context = context,
                    appWidgetManager = appWidgetManager,
                    appWidgetId = id,
                    config = config,
                    options = options,
                    forceCompact = false
                )
            }

            val stripIds = appWidgetManager.getAppWidgetIds(
                ComponentName(context, MiniAppStripWidgetProvider::class.java)
            )
            for (id in stripIds) {
                if (onlyWidgetId >= 0 && id != onlyWidgetId) continue
                if (filterApp.isNotBlank()) {
                    val bound = prefs.getString("widget_app_$id", null)
                    if (bound != null && !bound.equals(filterApp, ignoreCase = true)) continue
                }
                val options = appWidgetManager.getAppWidgetOptions(id)
                val config = getConfigForWidget(context, id, intent)
                updateSingleWidget(
                    context = context,
                    appWidgetManager = appWidgetManager,
                    appWidgetId = id,
                    config = config,
                    options = options,
                    forceCompact = false,
                    forceStrip = true
                )
            }

            val compactIds = appWidgetManager.getAppWidgetIds(
                ComponentName(context, MiniAppCompactWidgetProvider::class.java)
            )
            for (id in compactIds) {
                if (onlyWidgetId >= 0 && id != onlyWidgetId) continue
                if (filterApp.isNotBlank()) {
                    val bound = prefs.getString("widget_app_$id", null)
                    if (bound != null && !bound.equals(filterApp, ignoreCase = true)) continue
                }
                val options = appWidgetManager.getAppWidgetOptions(id)
                val config = getConfigForWidget(context, id, intent)
                updateSingleWidget(
                    context = context,
                    appWidgetManager = appWidgetManager,
                    appWidgetId = id,
                    config = config,
                    options = options,
                    forceCompact = true
                )
            }
        }

        fun getPinnedWidgetsJson(context: Context, filterAppFolder: String? = null): String {
            val arr = JSONArray()
            try {
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val filter = filterAppFolder?.trim().orEmpty()

                fun appendIds(ids: IntArray, forceCompact: Boolean, forceStrip: Boolean) {
                    for (id in ids) {
                        val boundApp = prefs.getString("widget_app_$id", null).orEmpty()
                        if (filter.isNotBlank() && boundApp.isNotBlank() && !boundApp.equals(filter, ignoreCase = true)) {
                            continue
                        }
                        val opts = appWidgetManager.getAppWidgetOptions(id)
                        val defaultW = when {
                            forceCompact -> 140
                            else -> 280
                        }
                        val defaultH = when {
                            forceCompact -> 140
                            forceStrip -> 64
                            else -> 130
                        }
                        val wDp = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, defaultW) ?: defaultW
                        val hDp = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, defaultH) ?: defaultH
                        val maxWDp = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, wDp) ?: wDp
                        val maxHDp = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, hDp) ?: hDp
                        val slot = classifyWidgetSlot(forceCompact, forceStrip, wDp, hDp)
                        val sizesArr = JSONArray()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            val rawSizes: ArrayList<SizeF>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                opts?.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
                            } else {
                                @Suppress("DEPRECATION")
                                opts?.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                            }
                            rawSizes?.forEach { sz ->
                                sizesArr.put(
                                    JSONObject().apply {
                                        put("widthDp", sz.width.roundToInt())
                                        put("heightDp", sz.height.roundToInt())
                                    }
                                )
                            }
                        }
                        arr.put(
                            JSONObject().apply {
                                put("widgetId", id)
                                put("appFolder", boundApp)
                                put("slot", slot)
                                put("isCompact", slot == "compact")
                                put("isStrip", slot == "strip")
                                put("widthDp", wDp)
                                put("heightDp", hDp)
                                put("maxWidthDp", maxWDp)
                                put("maxHeightDp", maxHDp)
                                if (sizesArr.length() > 0) put("actualSizes", sizesArr)
                            }
                        )
                    }
                }

                appendIds(appWidgetManager.getAppWidgetIds(ComponentName(context, MiniAppWidgetProvider::class.java)), false, false)
                appendIds(appWidgetManager.getAppWidgetIds(ComponentName(context, MiniAppStripWidgetProvider::class.java)), false, true)
                appendIds(appWidgetManager.getAppWidgetIds(ComponentName(context, MiniAppCompactWidgetProvider::class.java)), true, false)
            } catch (e: Exception) {
                Log.w(TAG, "getPinnedWidgetsJson failed", e)
            }
            return arr.toString()
        }

        fun countPinnedWidgetsForApp(context: Context, appFolder: String): Int {
            if (appFolder.isBlank()) return 0
            return try {
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val allIds = appWidgetManager.getAppWidgetIds(ComponentName(context, MiniAppWidgetProvider::class.java)) +
                    appWidgetManager.getAppWidgetIds(ComponentName(context, MiniAppStripWidgetProvider::class.java)) +
                    appWidgetManager.getAppWidgetIds(ComponentName(context, MiniAppCompactWidgetProvider::class.java))
                allIds.count { id ->
                    prefs.getString("widget_app_$id", null)?.equals(appFolder, ignoreCase = true) == true
                }
            } catch (_: Exception) {
                0
            }
        }

        fun syncAutoRefreshSchedule(context: Context, appFolder: String, intervalMs: Long) {
            val clean = appFolder.trim()
            if (clean.isBlank()) return
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            synchronized(autoRefreshLock) {
                val apps = prefs.getStringSet(KEY_AUTO_REFRESH_APPS, emptySet())?.toMutableSet() ?: mutableSetOf()
                if (intervalMs <= 0L) {
                    apps.remove(clean)
                    prefs.edit()
                        .putStringSet(KEY_AUTO_REFRESH_APPS, apps)
                        .remove("$KEY_AUTO_REFRESH_INTERVAL_PREFIX$clean")
                        .remove("$KEY_AUTO_REFRESH_LAST_AT_PREFIX$clean")
                        .remove("$KEY_AUTO_REFRESH_SKIPPED_PREFIX$clean")
                        .apply()
                    cancelAutoRefreshAlarm(context, clean)
                    return
                }
                val safeInterval = intervalMs.coerceAtLeast(MIN_AUTO_REFRESH_MS)
                apps.add(clean)
                val editor = prefs.edit()
                    .putStringSet(KEY_AUTO_REFRESH_APPS, apps)
                    .putLong("$KEY_AUTO_REFRESH_INTERVAL_PREFIX$clean", safeInterval)
                    .putBoolean("$KEY_AUTO_REFRESH_SKIPPED_PREFIX$clean", false)
                if (prefs.getLong("$KEY_AUTO_REFRESH_LAST_AT_PREFIX$clean", 0L) <= 0L) {
                    editor.putLong("$KEY_AUTO_REFRESH_LAST_AT_PREFIX$clean", System.currentTimeMillis())
                }
                editor.apply()
                scheduleNextAutoRefreshAlarm(context, clean, safeInterval)
            }
        }

        fun ensureAutoRefreshScheduled(context: Context, appFolder: String, intervalMs: Long) {
            val clean = appFolder.trim()
            if (clean.isBlank() || intervalMs < MIN_AUTO_REFRESH_MS) return
            val safeInterval = intervalMs.coerceAtLeast(MIN_AUTO_REFRESH_MS)
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val alreadySynced = synchronized(autoRefreshLock) {
                val apps = prefs.getStringSet(KEY_AUTO_REFRESH_APPS, emptySet()).orEmpty()
                val storedInterval = prefs.getLong("$KEY_AUTO_REFRESH_INTERVAL_PREFIX$clean", 0L)
                apps.contains(clean) && storedInterval == safeInterval
            }
            if (!alreadySynced) {
                syncAutoRefreshSchedule(context, clean, safeInterval)
            }
        }

        fun rescheduleAllAutoRefreshes(context: Context) {
            try {
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val apps = prefs.getStringSet(KEY_AUTO_REFRESH_APPS, emptySet())?.toList().orEmpty()
                for (folder in apps) {
                    val interval = prefs.getLong("$KEY_AUTO_REFRESH_INTERVAL_PREFIX$folder", 0L)
                    if (interval >= MIN_AUTO_REFRESH_MS && countPinnedWidgetsForApp(context, folder) > 0) {
                        val skipped = prefs.getBoolean("$KEY_AUTO_REFRESH_SKIPPED_PREFIX$folder", false)
                        scheduleNextAutoRefreshAlarm(
                            context,
                            folder,
                            computeNextAutoRefreshDelayMs(interval, skipped)
                        )
                    } else {
                        syncAutoRefreshSchedule(context, folder, 0L)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "rescheduleAllAutoRefreshes failed", e)
            }
        }

        fun runCatchUpAutoRefreshesIfDueAsync(context: Context) {
            val appCtx = context.applicationContext
            Thread({
                runCatchUpAutoRefreshesIfDue(appCtx)
            }, "widget-auto-refresh-catchup").apply {
                isDaemon = true
                start()
            }
        }

        fun runCatchUpAutoRefreshesIfDue(
            context: Context,
            onlyApps: Set<String>? = null,
            pendingResultProvider: (() -> BroadcastReceiver.PendingResult)? = null
        ) {
            try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null && !pm.isInteractive) return

                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val candidates = (onlyApps?.toList()
                    ?: prefs.getStringSet(KEY_AUTO_REFRESH_APPS, emptySet())?.toList().orEmpty())
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                if (candidates.isEmpty()) return

                val now = System.currentTimeMillis()
                val dueApps = mutableListOf<Pair<String, Long>>()

                for (folder in candidates) {
                    val pinnedCount = countPinnedWidgetsForApp(context, folder)
                    val interval = prefs.getLong("$KEY_AUTO_REFRESH_INTERVAL_PREFIX$folder", 0L)
                    if (interval < MIN_AUTO_REFRESH_MS || pinnedCount == 0) {
                        if (interval > 0L && pinnedCount == 0) {
                            syncAutoRefreshSchedule(context, folder, 0L)
                        }
                        continue
                    }
                    val claimed = synchronized(autoRefreshLock) {
                        val currentInterval = prefs.getLong("$KEY_AUTO_REFRESH_INTERVAL_PREFIX$folder", 0L)
                        val lastAt = prefs.getLong("$KEY_AUTO_REFRESH_LAST_AT_PREFIX$folder", 0L)
                        val skipped = prefs.getBoolean("$KEY_AUTO_REFRESH_SKIPPED_PREFIX$folder", false)
                        if (shouldRunCatchUpRefresh(now, lastAt, currentInterval, skipped)) {
                            prefs.edit()
                                .putLong("$KEY_AUTO_REFRESH_LAST_AT_PREFIX$folder", now)
                                .putBoolean("$KEY_AUTO_REFRESH_SKIPPED_PREFIX$folder", false)
                                .apply()
                            true
                        } else {
                            false
                        }
                    }
                    if (claimed) {
                        dueApps.add(folder to interval)
                    }
                }

                if (dueApps.isEmpty()) return

                val headlessPayloads = mutableListOf<MiniAppActionPayload>()
                for ((folder, interval) in dueApps) {
                    scheduleNextAutoRefreshAlarm(context, folder, computeNextAutoRefreshDelayMs(interval, false))
                    val payload = runFastAutoRefreshOrBuildHeadlessPayload(context, folder)
                    if (payload != null) {
                        headlessPayloads.add(payload)
                    }
                }

                if (headlessPayloads.isEmpty()) return
                val pendingResult = pendingResultProvider?.invoke()
                val remaining = java.util.concurrent.atomic.AtomicInteger(headlessPayloads.size)
                for (payload in headlessPayloads) {
                    HeadlessMiniAppRunner.runAction(
                        context = context,
                        payload = payload,
                        timeoutMs = HeadlessMiniAppRunner.DEFAULT_TIMEOUT_MS,
                        onComplete = {
                            if (remaining.decrementAndGet() == 0) {
                                try { pendingResult?.finish() } catch (_: Exception) {}
                            }
                        }
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "runCatchUpAutoRefreshesIfDue failed", e)
            }
        }

        private fun runFastAutoRefreshOrBuildHeadlessPayload(
            context: Context,
            appFolder: String
        ): MiniAppActionPayload? {
            val cfg = getConfigForAppFolder(context, appFolder, null)
            // Zero-WebView native fast path (~5ms, 0 MB WebView RAM, virtually 0% battery!)
            val hasNativeTokens = cfg.elementsJson.contains("{{") ||
                cfg.title.contains("{{") || cfg.line1.contains("{{") ||
                cfg.line2.contains("{{") || cfg.line3.contains("{{") ||
                cfg.status.contains("{{")
            if (cfg.nativeOnlyRefresh || (hasNativeTokens && cfg.canvasPath.isBlank() && cfg.canvasData.isBlank())) {
                WidgetCanvasEngine.invalidateCachesForApp(appFolder)
                updateAllWidgets(context, null, onlyAppFolder = appFolder)
                return null
            }

            val resolvedTarget = resolveTargetAppUrl(context, cfg.targetApp.ifBlank { appFolder }).orEmpty()
            if (resolvedTarget.isBlank()) return null

            val payload = MiniAppActionPayload(
                actionId = cfg.refreshActionId.ifBlank { "refresh" },
                replyText = "",
                notificationId = -1,
                widgetId = -1,
                source = "widget_auto",
                dataJson = "",
                appPath = resolvedTarget,
                appTitle = cfg.targetTitle.ifBlank { cfg.title }
            )

            // Fast path if WebView is already live
            if (LiveMiniAppHostRegistry.dispatchActionToLiveWebView(resolvedTarget, payload.toEventJsonString())) {
                return null
            }
            return payload
        }

        private fun extractExplicitRefreshIntervalMs(intent: Intent): Long? {
            if (intent.hasExtra("refreshIntervalMs")) {
                val raw = try {
                    @Suppress("DEPRECATION")
                    intent.extras?.get("refreshIntervalMs")
                } catch (_: Exception) {
                    null
                }
                val parsed = when (raw) {
                    is Long -> raw
                    is Int -> raw.toLong()
                    is Number -> raw.toLong()
                    is String -> raw.trim().toLongOrNull()
                    else -> null
                }
                return parsed?.takeIf { it > 0L }
            }
            val jsonStr = intent.getStringExtra("json")?.trim().orEmpty()
            if (jsonStr.startsWith("{")) {
                return try {
                    val obj = JSONObject(jsonStr)
                    if (obj.has("refreshIntervalMs")) {
                        obj.optLong("refreshIntervalMs", -1L).takeIf { it > 0L }
                    } else {
                        null
                    }
                } catch (_: Exception) {
                    null
                }
            }
            return null
        }

        private fun buildAutoRefreshPendingIntent(context: Context, appFolder: String): PendingIntent {
            val reqCode = ((appFolder.lowercase(Locale.ROOT).hashCode()) and 0x7fffffff) % 500_000 + 900_000
            val intent = Intent(context, MiniAppWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_AUTO_REFRESH
                putExtra(EXTRA_INTERNAL_TOKEN, getOrCreateInternalToken(context))
                putExtra("appFolder", appFolder)
                flags = Intent.FLAG_RECEIVER_FOREGROUND
            }
            return PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun scheduleNextAutoRefreshAlarm(context: Context, appFolder: String, delayMs: Long) {
            try {
                val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                val triggerAt = System.currentTimeMillis() + delayMs.coerceAtLeast(MIN_AUTO_REFRESH_MS)
                val pi = buildAutoRefreshPendingIntent(context, appFolder)
                am.set(AlarmManager.RTC, triggerAt, pi)
            } catch (e: Exception) {
                Log.w(TAG, "scheduleNextAutoRefreshAlarm failed for $appFolder", e)
            }
        }

        private fun cancelAutoRefreshAlarm(context: Context, appFolder: String) {
            try {
                val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
                am.cancel(buildAutoRefreshPendingIntent(context, appFolder))
            } catch (_: Exception) {}
        }

        fun updateSingleWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            config: WidgetConfig,
            options: Bundle?,
            forceCompact: Boolean,
            forceStrip: Boolean = false
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val sizes: ArrayList<SizeF>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    options?.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES, SizeF::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    options?.getParcelableArrayList(AppWidgetManager.OPTION_APPWIDGET_SIZES)
                }
                if (!sizes.isNullOrEmpty()) {
                    val sizeMap = LinkedHashMap<SizeF, RemoteViews>()
                    val chosenSizes = if (sizes.size > 3) {
                        val sorted = sizes.sortedBy { it.width * it.height }
                        listOf(sorted.first(), sorted[sorted.size / 2], sorted.last())
                            .distinctBy { "${(it.width / 8f).roundToInt()}x${(it.height / 8f).roundToInt()}" }
                    } else {
                        sizes
                    }
                    val maxPxPerBucket = when {
                        chosenSizes.size == 1 -> 1280
                        chosenSizes.size == 2 -> 1152
                        chosenSizes.size == 3 -> 1080
                        else -> 960
                    }
                    for (sz in chosenSizes) {
                        val wDp = sz.width.roundToInt().coerceAtLeast(60)
                        val hDp = sz.height.roundToInt().coerceAtLeast(40)
                        val slot = classifyWidgetSlot(forceCompact, forceStrip, wDp, hDp)
                        sizeMap[sz] = buildWidgetRemoteViews(
                            context = context,
                            appWidgetId = appWidgetId,
                            config = config,
                            widthDp = wDp,
                            heightDp = hDp,
                            isCompact = slot == "compact",
                            maxCanvasPx = maxPxPerBucket,
                            isStrip = slot == "strip"
                        )
                    }
                    if (sizeMap.isNotEmpty()) {
                        try {
                            appWidgetManager.updateAppWidget(appWidgetId, RemoteViews(sizeMap))
                        } catch (e: Exception) {
                            Log.w(TAG, "Multi-size updateAppWidget failed (falling back to single view)", e)
                            runCatching { appWidgetManager.updateAppWidget(appWidgetId, sizeMap.values.first()) }
                        }
                        return
                    }
                }
            }

            val defaultW = if (forceCompact) 140 else 280
            val defaultH = when {
                forceCompact -> 140
                forceStrip -> 64
                else -> 130
            }
            val minWidthDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, defaultW) ?: defaultW
            val minHeightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, defaultH) ?: defaultH
            val slot = classifyWidgetSlot(forceCompact, forceStrip, minWidthDp, minHeightDp)

            val views = buildWidgetRemoteViews(
                context = context,
                appWidgetId = appWidgetId,
                config = config,
                widthDp = minWidthDp,
                heightDp = minHeightDp,
                isCompact = slot == "compact",
                maxCanvasPx = 1200,
                isStrip = slot == "strip"
            )
            try {
                appWidgetManager.updateAppWidget(appWidgetId, views)
            } catch (e: Exception) {
                Log.w(TAG, "updateAppWidget failed", e)
            }
        }

        internal fun buildWidgetRemoteViews(
            context: Context,
            appWidgetId: Int,
            config: WidgetConfig,
            widthDp: Int,
            heightDp: Int,
            isCompact: Boolean,
            maxCanvasPx: Int = 1200,
            isStrip: Boolean = false
        ): RemoteViews {
            val density = context.resources.displayMetrics.density.coerceIn(1.5f, 3.5f)
            val canvasWidthPx = (widthDp * density).toInt().coerceIn(320, maxCanvasPx)
            val canvasHeightPx = (heightDp * density).toInt().coerceIn(if (isStrip) 110 else 180, maxCanvasPx)

            val layoutId = if (isCompact) R.layout.widget_miniapp_compact else R.layout.widget_miniapp
            val views = RemoteViews(context.packageName, layoutId)

            // 1. Render 100% Crisp Canvas Bitmap + capture exact drawn contentRect (zero stretch/drift!)
            val (canvasBitmap, drawnRect) = WidgetCanvasEngine.renderWidgetCanvasBitmapWithBounds(
                context = context,
                config = config,
                widthPx = canvasWidthPx,
                heightPx = canvasHeightPx,
                isCompact = isCompact,
                appWidgetId = appWidgetId,
                isStrip = isStrip
            )
            views.setImageViewBitmap(R.id.widget_canvas_view, canvasBitmap)
            val normLeft = (drawnRect.left / canvasWidthPx.toFloat()).coerceIn(0f, 0.9f)
            val normTop = (drawnRect.top / canvasHeightPx.toFloat()).coerceIn(0f, 0.9f)
            val normW = (drawnRect.width() / canvasWidthPx.toFloat()).coerceIn(0.1f, 1f - normLeft)
            val normH = (drawnRect.height() / canvasHeightPx.toFloat()).coerceIn(0.1f, 1f - normTop)

            // 2. Main Canvas Tap PendingIntent (Deep-link to bound MiniApp or MainActivity)
            val launchPendingIntent = createLaunchPendingIntent(
                context = context,
                requestCode = appWidgetId * 100 + 1,
                targetApp = config.targetApp,
                targetTitle = config.targetTitle.ifBlank { config.title },
                widgetId = appWidgetId,
                actionId = "widget_click",
                dataJson = ""
            )
            views.setOnClickPendingIntent(R.id.widget_canvas_main_tap, launchPendingIntent)

            // 3. Multi-Button Interactive Hotspots Overlay (12 static slots + soft ripple feedback)
            val effectiveHotspotsJson = when {
                isCompact && config.hotspotsCompactJson.isNotBlank() -> config.hotspotsCompactJson
                isStrip && config.hotspotsStripJson.isNotBlank() -> config.hotspotsStripJson
                else -> config.hotspotsJson
            }
            val hotspots = WidgetCanvasEngine.parseHotspots(effectiveHotspotsJson)
            val hotspotWrapIds = intArrayOf(
                R.id.widget_hotspot_wrap_0, R.id.widget_hotspot_wrap_1,
                R.id.widget_hotspot_wrap_2, R.id.widget_hotspot_wrap_3,
                R.id.widget_hotspot_wrap_4, R.id.widget_hotspot_wrap_5,
                R.id.widget_hotspot_wrap_6, R.id.widget_hotspot_wrap_7,
                R.id.widget_hotspot_wrap_8, R.id.widget_hotspot_wrap_9,
                R.id.widget_hotspot_wrap_10, R.id.widget_hotspot_wrap_11
            )
            val hotspotBtnIds = intArrayOf(
                R.id.widget_hotspot_btn_0, R.id.widget_hotspot_btn_1,
                R.id.widget_hotspot_btn_2, R.id.widget_hotspot_btn_3,
                R.id.widget_hotspot_btn_4, R.id.widget_hotspot_btn_5,
                R.id.widget_hotspot_btn_6, R.id.widget_hotspot_btn_7,
                R.id.widget_hotspot_btn_8, R.id.widget_hotspot_btn_9,
                R.id.widget_hotspot_btn_10, R.id.widget_hotspot_btn_11
            )

            for (wrapId in hotspotWrapIds) {
                views.setViewVisibility(wrapId, View.GONE)
            }

            if (hotspots.isNotEmpty()) {
                views.setViewVisibility(R.id.widget_hotspots_container, View.VISIBLE)
                if (!isCompact) {
                    // Hide legacy fixed corner hotspots so custom canvas buttons own 100% of touch zones
                    views.setViewVisibility(R.id.widget_refresh_btn, View.GONE)
                    views.setViewVisibility(R.id.widget_action_btn, View.GONE)
                }

                val realDensity = context.resources.displayMetrics.density.coerceAtLeast(1f)
                val totalWidthPx = (widthDp * realDensity).roundToInt().coerceAtLeast(80)
                val totalHeightPx = (heightDp * realDensity).roundToInt().coerceAtLeast(60)
                val contentLeftPx = normLeft * totalWidthPx
                val contentTopPx = normTop * totalHeightPx
                val contentWidthPx = normW * totalWidthPx
                val contentHeightPx = normH * totalHeightPx
                val minTouchPx = (24 * realDensity).roundToInt()

                val activeCount = minOf(hotspots.size, hotspotWrapIds.size)
                for (index in 0 until activeCount) {
                    val hs = hotspots[index]
                    val wrapId = hotspotWrapIds[index]
                    val btnId = hotspotBtnIds[index]

                    val leftPx = (contentLeftPx + hs.xFrac * contentWidthPx).roundToInt()
                        .coerceIn(0, (totalWidthPx - minTouchPx).coerceAtLeast(0))
                    val topPx = (contentTopPx + hs.yFrac * contentHeightPx).roundToInt()
                        .coerceIn(0, (totalHeightPx - minTouchPx).coerceAtLeast(0))
                    val wPx = (hs.wFrac * contentWidthPx).roundToInt()
                        .coerceIn(minTouchPx, (totalWidthPx - leftPx).coerceAtLeast(minTouchPx))
                    val hPx = (hs.hFrac * contentHeightPx).roundToInt()
                        .coerceIn(minTouchPx, (totalHeightPx - topPx).coerceAtLeast(minTouchPx))
                    val rightPx = (totalWidthPx - leftPx - wPx).coerceAtLeast(0)
                    val bottomPx = (totalHeightPx - topPx - hPx).coerceAtLeast(0)

                    placeOverlayBox(views, wrapId, btnId, leftPx, topPx, wPx, hPx, rightPx, bottomPx)
                    views.setContentDescription(btnId, hs.label.ifBlank { hs.id })

                    val hsPendingIntent = createHotspotPendingIntent(
                        context = context,
                        appWidgetId = appWidgetId,
                        config = config,
                        hotspot = hs,
                        index = index
                    )
                    views.setOnClickPendingIntent(btnId, hsPendingIntent)
                }
            } else {
                views.setViewVisibility(R.id.widget_hotspots_container, View.GONE)
                if (!isCompact) {
                    views.setViewVisibility(R.id.widget_refresh_btn, View.VISIBLE)
                    views.setViewVisibility(R.id.widget_action_btn, View.VISIBLE)

                    // 3. Top-Right Refresh Hotspot PendingIntent (Legacy fallback)
                    val refreshIntent = Intent(context, MiniAppWidgetProvider::class.java).apply {
                        action = ACTION_UPDATE_WIDGET
                        putExtra(EXTRA_MANUAL_REFRESH, true)
                        flags = Intent.FLAG_RECEIVER_FOREGROUND
                    }
                    val refreshPendingIntent = PendingIntent.getBroadcast(
                        context,
                        appWidgetId * 100 + 2,
                        refreshIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    views.setOnClickPendingIntent(R.id.widget_refresh_btn, refreshPendingIntent)

                    // 4. Bottom-Right Action Hotspot PendingIntent (Legacy fallback)
                    if (config.termuxCommand.isNotBlank() || config.shizukuCommand.isNotBlank()) {
                        val actionBtnIntent = Intent(context, MiniAppWidgetProvider::class.java).apply {
                            action = ACTION_WIDGET_BUTTON
                            putExtra(EXTRA_INTERNAL_TOKEN, getOrCreateInternalToken(context))
                            putExtra("termuxCommand", config.termuxCommand)
                            putExtra("shizukuCommand", config.shizukuCommand)
                            flags = Intent.FLAG_RECEIVER_FOREGROUND
                        }
                        val actionBtnPending = PendingIntent.getBroadcast(
                            context,
                            appWidgetId * 100 + 3,
                            actionBtnIntent,
                            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                        )
                        views.setOnClickPendingIntent(R.id.widget_action_btn, actionBtnPending)
                    } else {
                        val btnTarget = config.buttonTargetApp.ifBlank { config.targetApp }
                        val btnPending = createLaunchPendingIntent(
                            context = context,
                            requestCode = appWidgetId * 100 + 4,
                            targetApp = btnTarget,
                            targetTitle = config.targetTitle.ifBlank { config.title },
                            widgetId = appWidgetId,
                            actionId = "widget_action",
                            dataJson = ""
                        )
                        views.setOnClickPendingIntent(R.id.widget_action_btn, btnPending)
                    }
                }
            }

            // 4. Optional Zero-Battery OS-Ticking Live Clock & Countdown Overlays
            val effectiveLiveJson = when {
                isCompact && config.liveOverlaysCompactJson.isNotBlank() -> config.liveOverlaysCompactJson
                isStrip && config.liveOverlaysStripJson.isNotBlank() -> config.liveOverlaysStripJson
                else -> config.liveOverlaysJson
            }
            applyLiveOverlays(context, views, effectiveLiveJson, widthDp, heightDp, normLeft, normTop, normW, normH)

            return views
        }

        private fun placeOverlayBox(
            views: RemoteViews,
            wrapId: Int,
            childId: Int,
            leftPx: Int,
            topPx: Int,
            wPx: Int,
            hPx: Int,
            rightPx: Int,
            bottomPx: Int
        ) {
            views.setViewVisibility(wrapId, View.VISIBLE)
            // Use classic setViewPadding on the match_parent wrapper for 100% OEM launcher compatibility
            // (some launchers ignore RemoteViews.setViewLayoutMargin MARGIN_TOP on nested FrameLayouts).
            views.setViewPadding(wrapId, leftPx, topPx, rightPx, bottomPx)
        }

        private fun fitOverlayTextSizeSp(
            context: Context,
            requestedSp: Float,
            boxWidthPx: Int,
            boxHeightPx: Int,
            sampleText: String,
            bold: Boolean
        ): Float {
            val dm = context.resources.displayMetrics
            val fontScale = context.resources.configuration.fontScale.coerceAtLeast(0.75f)
            val scaledDensity = (dm.density * fontScale).coerceAtLeast(1f)
            val safeMaxSp = requestedSp.coerceIn(8f, 72f)
            val maxH = (boxHeightPx * 0.86f).coerceAtLeast(10f)
            val maxW = (boxWidthPx * 0.94f).coerceAtLeast(16f)

            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(
                    if (bold) "sans-serif-medium" else "sans-serif",
                    if (bold) Typeface.BOLD else Typeface.NORMAL
                )
                textSize = safeMaxSp * scaledDensity
            }
            val measuredW = paint.measureText(sampleText.ifBlank { "88:88" }).coerceAtLeast(1f)
            val fm = paint.fontMetrics
            val measuredH = (fm.descent - fm.ascent).coerceAtLeast(1f)
            val scaleFactor = minOf(1f, maxW / measuredW, maxH / measuredH)
            return (safeMaxSp * scaleFactor).coerceIn(7f, safeMaxSp)
        }

        private fun applyLiveOverlays(
            context: Context,
            views: RemoteViews,
            liveOverlaysJson: String,
            widthDp: Int,
            heightDp: Int,
            contentLeftFrac: Float = 0f,
            contentTopFrac: Float = 0f,
            contentWidthFrac: Float = 1f,
            contentHeightFrac: Float = 1f
        ) {
            views.setViewVisibility(R.id.widget_live_overlay_container, View.GONE)
            views.setViewVisibility(R.id.widget_live_clock_wrap_0, View.GONE)
            views.setViewVisibility(R.id.widget_live_clock_wrap_1, View.GONE)
            views.setViewVisibility(R.id.widget_live_chrono_wrap_0, View.GONE)

            val trimmed = liveOverlaysJson.trim()
            if (trimmed.isEmpty() || !trimmed.startsWith("[")) return

            val arr = try { JSONArray(trimmed) } catch (_: Exception) { return }
            if (arr.length() == 0) return

            val realDensity = context.resources.displayMetrics.density.coerceAtLeast(1f)
            val totalWidthPx = (widthDp * realDensity).roundToInt().coerceAtLeast(80)
            val totalHeightPx = (heightDp * realDensity).roundToInt().coerceAtLeast(60)
            val contentLeftPx = contentLeftFrac * totalWidthPx
            val contentTopPx = contentTopFrac * totalHeightPx
            val contentWidthPx = contentWidthFrac * totalWidthPx
            val contentHeightPx = contentHeightFrac * totalHeightPx
            val clockWraps = intArrayOf(R.id.widget_live_clock_wrap_0, R.id.widget_live_clock_wrap_1)
            val clockViews = intArrayOf(R.id.widget_live_clock_0, R.id.widget_live_clock_1)
            var nextClock = 0
            var chronoUsed = false
            var anyVisible = false

            fun pct(obj: JSONObject, key: String, fallback: Float): Float {
                val raw = obj.opt(key) ?: return fallback
                if (raw is String) {
                    val s = raw.trim()
                    if (s.endsWith("%")) {
                        return (s.removeSuffix("%").trim().toFloatOrNull() ?: return fallback) / 100f
                    }
                    val parsed = s.toFloatOrNull() ?: return fallback
                    return if (parsed > 0f && parsed < 1f && key in listOf("x", "y", "w", "h")) parsed else (parsed / 100f)
                }
                val v = obj.optDouble(key, Double.NaN).toFloat()
                if (v.isNaN()) return fallback
                return if (v > 0f && v < 1f && key in listOf("x", "y", "w", "h")) v else (v / 100f)
            }

            fun positionBox(wrapId: Int, childId: Int, obj: JSONObject): Pair<Int, Int> {
                val xf = pct(obj, "x", 0f).coerceIn(0f, 0.96f)
                val yf = pct(obj, "y", 0f).coerceIn(0f, 0.96f)
                val wf = pct(obj, "w", 0.3f).coerceIn(0.06f, (1f - xf).coerceAtLeast(0.06f))
                val hf = pct(obj, "h", 0.25f).coerceIn(0.06f, (1f - yf).coerceAtLeast(0.06f))
                val leftPx = (contentLeftPx + xf * contentWidthPx).roundToInt().coerceIn(0, totalWidthPx - 10)
                val topPx = (contentTopPx + yf * contentHeightPx).roundToInt().coerceIn(0, totalHeightPx - 10)
                val wPx = (wf * contentWidthPx).roundToInt().coerceIn(10, (totalWidthPx - leftPx).coerceAtLeast(10))
                val hPx = (hf * contentHeightPx).roundToInt().coerceIn(10, (totalHeightPx - topPx).coerceAtLeast(10))
                val rightPx = (totalWidthPx - leftPx - wPx).coerceAtLeast(0)
                val bottomPx = (totalHeightPx - topPx - hPx).coerceAtLeast(0)
                placeOverlayBox(views, wrapId, childId, leftPx, topPx, wPx, hPx, rightPx, bottomPx)
                return Pair(wPx, hPx)
            }

            fun resolveGravity(align: String): Int = when (align.trim().lowercase(Locale.ROOT)) {
                "left", "start" -> Gravity.START or Gravity.CENTER_VERTICAL
                "right", "end" -> Gravity.END or Gravity.CENTER_VERTICAL
                else -> Gravity.CENTER
            }

            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val type = obj.optString("type", "clock").trim().lowercase(Locale.ROOT)
                val colorInt = WidgetCanvasEngine.parseColorSafe(obj.optString("color", "#FFFFFF"), android.graphics.Color.WHITE)
                val requestedSp = obj.optDouble("sizeSp", obj.optDouble("textSizeSp", 20.0)).toFloat().coerceIn(8f, 72f)
                val autoSize = obj.optBoolean("autoSize", true)
                val fitSampleOverride = obj.optString("fitSample", "").trim()
                val align = obj.optString("align", "center")

                if ((type == "countdown" || type == "chronometer" || type == "timer") && !chronoUsed) {
                    val targetMs = obj.optLong("targetEpochMs", obj.optLong("targetMs", 0L))
                    val countDown = obj.optBoolean("countDown", type == "countdown")
                    val fmt = obj.optString("format", "%s").ifBlank { "%s" }
                    val elapsedBase = if (targetMs > 0L) {
                        SystemClock.elapsedRealtime() + (targetMs - System.currentTimeMillis())
                    } else {
                        SystemClock.elapsedRealtime()
                    }
                    val (boxW, boxH) = positionBox(R.id.widget_live_chrono_wrap_0, R.id.widget_live_chrono_0, obj)
                    val sample = fitSampleOverride.ifBlank { "88:88:88" }
                    val sizeSp = if (autoSize) fitOverlayTextSizeSp(context, requestedSp, boxW, boxH, sample, bold = true) else requestedSp
                    views.setTextColor(R.id.widget_live_chrono_0, colorInt)
                    views.setTextViewTextSize(R.id.widget_live_chrono_0, TypedValue.COMPLEX_UNIT_SP, sizeSp)
                    views.setInt(R.id.widget_live_chrono_0, "setGravity", resolveGravity(align))
                    views.setChronometerCountDown(R.id.widget_live_chrono_0, countDown)
                    views.setChronometer(R.id.widget_live_chrono_0, elapsedBase, fmt, true)
                    chronoUsed = true
                    anyVisible = true
                } else if (nextClock < clockWraps.size) {
                    val wrapId = clockWraps[nextClock]
                    val viewId = clockViews[nextClock]
                    val fmt12 = obj.optString("format12", obj.optString("format", "h:mm"))
                    val fmt24 = obj.optString("format24", obj.optString("format", "HH:mm"))
                    val (boxW, boxH) = positionBox(wrapId, viewId, obj)
                    val sample = fitSampleOverride.ifBlank {
                        fmt24.replace(Regex("[Hhms]"), "8")
                            .replace("EEE", "Wed")
                            .replace("MMM", "Dec")
                            .replace("d", "26")
                            .ifBlank { "88:88" }
                    }
                    val sizeSp = if (autoSize) fitOverlayTextSizeSp(context, requestedSp, boxW, boxH, sample, bold = nextClock == 0) else requestedSp
                    views.setTextColor(viewId, colorInt)
                    views.setTextViewTextSize(viewId, TypedValue.COMPLEX_UNIT_SP, sizeSp)
                    views.setInt(viewId, "setGravity", resolveGravity(align))
                    views.setCharSequence(viewId, "setFormat12Hour", fmt12)
                    views.setCharSequence(viewId, "setFormat24Hour", fmt24)
                    nextClock++
                    anyVisible = true
                }
            }

            if (anyVisible) {
                views.setViewVisibility(R.id.widget_live_overlay_container, View.VISIBLE)
            }
        }

        private fun createHotspotPendingIntent(
            context: Context,
            appWidgetId: Int,
            config: WidgetConfig,
            hotspot: WidgetHotspot,
            index: Int
        ): PendingIntent {
            val reqCode = ((appWidgetId * 97 + index * 13 + hotspot.id.hashCode()) and 0x7fffffff) % 800_000 + 100_000
            val effectiveTargetApp = hotspot.targetApp.ifBlank { config.targetApp }
            val effectiveTitle = config.targetTitle.ifBlank { config.title }

            if (hotspot.mode == "intent" || hotspot.mode == "url") {
                val externalIntent = com.example.util.ExternalIntentHelper.buildExternalIntent(hotspot.intentUri)
                if (externalIntent != null) {
                    return PendingIntent.getActivity(
                        context,
                        reqCode,
                        externalIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                }
                return createLaunchPendingIntent(
                    context = context,
                    requestCode = reqCode,
                    targetApp = effectiveTargetApp,
                    targetTitle = effectiveTitle,
                    widgetId = appWidgetId,
                    actionId = hotspot.id,
                    dataJson = hotspot.dataJson
                )
            }

            if (hotspot.mode == "open") {
                return createLaunchPendingIntent(
                    context = context,
                    requestCode = reqCode,
                    targetApp = effectiveTargetApp,
                    targetTitle = effectiveTitle,
                    widgetId = appWidgetId,
                    actionId = hotspot.id,
                    dataJson = hotspot.dataJson
                )
            }

            val intent = Intent(context, MiniAppWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_HOTSPOT
                putExtra(EXTRA_INTERNAL_TOKEN, getOrCreateInternalToken(context))
                putExtra("widgetId", appWidgetId)
                putExtra("actionId", hotspot.id)
                putExtra("mode", hotspot.mode)
                putExtra("termuxCommand", hotspot.termuxCommand)
                putExtra("shizukuCommand", hotspot.shizukuCommand)
                putExtra("targetApp", effectiveTargetApp)
                putExtra("targetTitle", effectiveTitle)
                putExtra("dataJson", hotspot.dataJson)
                flags = Intent.FLAG_RECEIVER_FOREGROUND
            }
            return PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun createLaunchPendingIntent(
            context: Context,
            requestCode: Int,
            targetApp: String,
            targetTitle: String,
            widgetId: Int = -1,
            actionId: String = "widget_click",
            dataJson: String = ""
        ): PendingIntent {
            val resolvedUrl = resolveTargetAppUrl(context, targetApp)
            val intent = if (!resolvedUrl.isNullOrBlank()) {
                val payload = MiniAppActionPayload(
                    actionId = actionId,
                    replyText = "",
                    notificationId = -1,
                    widgetId = widgetId,
                    source = "widget",
                    dataJson = dataJson,
                    appPath = resolvedUrl,
                    appTitle = targetTitle
                )
                WebAppActivity.createLaunchIntent(
                    context = context,
                    path = resolvedUrl,
                    title = targetTitle
                ).apply {
                    putExtra(WebAppActivity.EXTRA_PENDING_ACTION_JSON, payload.toEventJsonString())
                }
            } else {
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
            }

            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        fun resolveTargetAppUrl(context: Context, rawTarget: String): String? {
            val trimmed = rawTarget.trim()
            if (trimmed.isEmpty()) return null
            if (trimmed.startsWith("file://") || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                return trimmed
            }

            val prefs = context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            val rootDirPath = prefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
                ?: DirectoryScanner.DEFAULT_DIR.absolutePath

            val directFile = if (trimmed.startsWith("/")) File(trimmed) else File(rootDirPath, trimmed)
            if (directFile.exists()) {
                return if (directFile.isDirectory) {
                    val indexHtml = File(directFile, "index.html")
                    if (indexHtml.exists()) {
                        "file://${indexHtml.absolutePath}"
                    } else {
                        val firstHtml = directFile.listFiles { _, name ->
                            name.endsWith(".html", ignoreCase = true)
                        }?.firstOrNull()
                        if (firstHtml != null) "file://${firstHtml.absolutePath}" else "file://${indexHtml.absolutePath}"
                    }
                } else {
                    "file://${directFile.absolutePath}"
                }
            }

            val htmlCandidate = File(rootDirPath, "$trimmed.html")
            if (htmlCandidate.exists() && htmlCandidate.isFile) {
                return "file://${htmlCandidate.absolutePath}"
            }

            return if (trimmed.startsWith("/")) "file://$trimmed" else "file://$rootDirPath/$trimmed"
        }
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val pendingApp = prefs.getString(KEY_PENDING_PIN_APP, null)
        val pendingConfig = prefs.getString(KEY_PENDING_PIN_CONFIG, null)
        val pendingTime = prefs.getLong(KEY_PENDING_PIN_TIME, 0L)
        val now = System.currentTimeMillis()

        val checkedApps = mutableSetOf<String>()
        for (appWidgetId in appWidgetIds) {
            val hasBoundApp = prefs.contains("widget_app_$appWidgetId")
            if (!hasBoundApp && !pendingApp.isNullOrBlank() && (now - pendingTime < 60_000L)) {
                prefs.edit()
                    .putString("widget_app_$appWidgetId", pendingApp)
                    .putString("widget_config_$appWidgetId", pendingConfig)
                    .remove(KEY_PENDING_PIN_APP)
                    .remove(KEY_PENDING_PIN_CONFIG)
                    .remove(KEY_PENDING_PIN_TIME)
                    .apply()
            }
            val options = appWidgetManager.getAppWidgetOptions(appWidgetId)
            val config = getConfigForWidget(context, appWidgetId, null)
            updateSingleWidget(
                context = context,
                appWidgetManager = appWidgetManager,
                appWidgetId = appWidgetId,
                config = config,
                options = options,
                forceCompact = this is MiniAppCompactWidgetProvider,
                forceStrip = this is MiniAppStripWidgetProvider
            )
            val boundApp = prefs.getString("widget_app_$appWidgetId", null).orEmpty().trim()
            if (boundApp.isNotBlank()) {
                checkedApps.add(boundApp)
                if (config.refreshIntervalMs >= MIN_AUTO_REFRESH_MS) {
                    ensureAutoRefreshScheduled(context, boundApp, config.refreshIntervalMs)
                }
            }
        }
        if (checkedApps.isNotEmpty()) {
            runCatchUpAutoRefreshesIfDue(
                context = context,
                onlyApps = checkedApps,
                pendingResultProvider = { goAsync() }
            )
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val runnerPrefs = context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
        val rootDir = File(
            runnerPrefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
                ?: DirectoryScanner.DEFAULT_DIR.absolutePath
        )
        val affectedApps = mutableSetOf<String>()
        val edit = prefs.edit()
        for (id in appWidgetIds) {
            val bound = prefs.getString("widget_app_$id", null).orEmpty()
            if (bound.isNotBlank()) {
                affectedApps.add(bound)
                runCatching {
                    val f = File(File(rootDir, bound), "canvas_widget_$id.png")
                    if (f.exists()) f.delete()
                }
            }
            edit.remove("widget_app_$id")
            edit.remove("widget_config_$id")
            edit.remove("widget_mode_$id")
            edit.remove("dock_active_app_$id")
        }
        edit.apply()
        for (folder in affectedApps) {
            if (countPinnedWidgetsForApp(context, folder) == 0) {
                syncAutoRefreshSchedule(context, folder, 0L)
            }
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        val config = getConfigForWidget(context, appWidgetId, null)
        updateSingleWidget(
            context = context,
            appWidgetManager = appWidgetManager,
            appWidgetId = appWidgetId,
            config = config,
            options = newOptions,
            forceCompact = this is MiniAppCompactWidgetProvider,
            forceStrip = this is MiniAppStripWidgetProvider
        )
        if (config.refreshOnResize) {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm == null || pm.isInteractive) {
                val resolvedTarget = resolveTargetAppUrl(context, config.targetApp).orEmpty()
                if (resolvedTarget.isNotBlank()) {
                    val wDp = newOptions.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 280)
                    val hDp = newOptions.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 130)
                    val slot = classifyWidgetSlot(
                        forceCompact = this@MiniAppWidgetProvider is MiniAppCompactWidgetProvider,
                        forceStrip = this@MiniAppWidgetProvider is MiniAppStripWidgetProvider,
                        widthDp = wDp,
                        heightDp = hDp
                    )
                    val payload = MiniAppActionPayload(
                        actionId = "widget_resize",
                        widgetId = appWidgetId,
                        source = "widget_resize",
                        dataJson = JSONObject().apply {
                            put("widthDp", wDp)
                            put("heightDp", hDp)
                            put("slot", slot)
                            put("isCompact", slot == "compact")
                            put("isStrip", slot == "strip")
                        }.toString(),
                        appPath = resolvedTarget,
                        appTitle = config.targetTitle.ifBlank { config.title }
                    )
                    if (!LiveMiniAppHostRegistry.dispatchActionToLiveWebView(resolvedTarget, payload.toEventJsonString())) {
                        HeadlessMiniAppRunner.runAction(context, payload, HeadlessMiniAppRunner.DEFAULT_TIMEOUT_MS)
                    }
                }
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val action = intent.action ?: return

        when (action) {
            ACTION_UPDATE_WIDGET,
            ACTION_UPDATE_WIDGET_ALT1,
            ACTION_UPDATE_WIDGET_ALT2 -> {
                Log.d(TAG, "Received widget update broadcast: $action")
                val targetApp = intent.getStringExtra("targetApp")
                    ?: intent.getStringExtra("appFolder")
                    ?: intent.getStringExtra("appName")
                val explicitIntervalMs = extractExplicitRefreshIntervalMs(intent)
                if (!targetApp.isNullOrBlank() && explicitIntervalMs != null && explicitIntervalMs >= MIN_AUTO_REFRESH_MS) {
                    ensureAutoRefreshScheduled(context, targetApp, explicitIntervalMs)
                }
                WidgetCanvasEngine.invalidateCachesForApp(targetApp)
                updateAllWidgets(context, intent)
                if (intent.getBooleanExtra(EXTRA_MANUAL_REFRESH, false)) {
                    Toast.makeText(context, "Widget Refreshed", Toast.LENGTH_SHORT).show()
                }
            }

            ACTION_WIDGET_AUTO_REFRESH -> {
                if (!isTrustedInternalIntent(context, intent)) {
                    Log.w(TAG, "Rejected untrusted external ACTION_WIDGET_AUTO_REFRESH broadcast")
                    return
                }
                val appFolder = intent.getStringExtra("appFolder").orEmpty().trim()
                if (appFolder.isBlank()) return
                val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val intervalMs = prefs.getLong("$KEY_AUTO_REFRESH_INTERVAL_PREFIX$appFolder", 0L)
                if (intervalMs < MIN_AUTO_REFRESH_MS || countPinnedWidgetsForApp(context, appFolder) == 0) {
                    syncAutoRefreshSchedule(context, appFolder, 0L)
                    return
                }

                // Battery-safe: skip waking JS when the screen is OFF, mark catch-up pending,
                // and schedule a short non-wakeup RTC retry instead of waiting a full interval.
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (pm != null && !pm.isInteractive) {
                    synchronized(autoRefreshLock) {
                        prefs.edit()
                            .putBoolean("$KEY_AUTO_REFRESH_SKIPPED_PREFIX$appFolder", true)
                            .apply()
                    }
                    scheduleNextAutoRefreshAlarm(
                        context,
                        appFolder,
                        computeNextAutoRefreshDelayMs(intervalMs, skippedWhileScreenOff = true)
                    )
                    return
                }

                val now = System.currentTimeMillis()
                synchronized(autoRefreshLock) {
                    prefs.edit()
                        .putLong("$KEY_AUTO_REFRESH_LAST_AT_PREFIX$appFolder", now)
                        .putBoolean("$KEY_AUTO_REFRESH_SKIPPED_PREFIX$appFolder", false)
                        .apply()
                }
                // Always schedule next tick first so the loop never stalls
                scheduleNextAutoRefreshAlarm(
                    context,
                    appFolder,
                    computeNextAutoRefreshDelayMs(intervalMs, skippedWhileScreenOff = false)
                )

                val payload = runFastAutoRefreshOrBuildHeadlessPayload(context, appFolder) ?: return

                val pendingResult = goAsync()
                HeadlessMiniAppRunner.runAction(
                    context = context,
                    payload = payload,
                    timeoutMs = HeadlessMiniAppRunner.DEFAULT_TIMEOUT_MS,
                    onComplete = {
                        try { pendingResult.finish() } catch (_: Exception) {}
                    }
                )
            }

            ACTION_WIDGET_PINNED -> {
                val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
                val boundApp = intent.getStringExtra("boundApp").orEmpty()
                val boundConfigPath = intent.getStringExtra("boundConfigPath").orEmpty()

                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    prefs.edit()
                        .putString("widget_app_$widgetId", boundApp)
                        .putString("widget_config_$widgetId", boundConfigPath)
                        .apply()
                    val appWidgetManager = AppWidgetManager.getInstance(context)
                    val options = appWidgetManager.getAppWidgetOptions(widgetId)
                    val config = getConfigForWidget(context, widgetId, null)
                    val pinnedIsCompact = this is MiniAppCompactWidgetProvider ||
                        isWidgetFromProvider(context, widgetId, MiniAppCompactWidgetProvider::class.java)
                    val pinnedIsStrip = this is MiniAppStripWidgetProvider ||
                        isWidgetFromProvider(context, widgetId, MiniAppStripWidgetProvider::class.java)
                    updateSingleWidget(
                        context = context,
                        appWidgetManager = appWidgetManager,
                        appWidgetId = widgetId,
                        config = config,
                        options = options,
                        forceCompact = pinnedIsCompact,
                        forceStrip = pinnedIsStrip
                    )
                    if (boundApp.isNotBlank() && config.refreshIntervalMs >= MIN_AUTO_REFRESH_MS) {
                        syncAutoRefreshSchedule(context, boundApp, config.refreshIntervalMs)
                    }
                }
            }

            ACTION_WIDGET_HOTSPOT -> {
                if (!isTrustedInternalIntent(context, intent)) {
                    Log.w(TAG, "Rejected untrusted external ACTION_WIDGET_HOTSPOT broadcast")
                    return
                }
                val widgetId = intent.getIntExtra("widgetId", -1)
                val actionId = intent.getStringExtra("actionId").orEmpty()
                val mode = intent.getStringExtra("mode").orEmpty().ifBlank { "headless" }
                val termuxCmd = intent.getStringExtra("termuxCommand").orEmpty()
                val shizukuCmd = intent.getStringExtra("shizukuCommand").orEmpty()
                val rawTargetApp = intent.getStringExtra("targetApp").orEmpty()
                val targetTitle = intent.getStringExtra("targetTitle").orEmpty().ifBlank { "MiniApp" }
                val dataJson = intent.getStringExtra("dataJson").orEmpty()

                Log.d(TAG, "Widget hotspot tapped: widgetId=$widgetId actionId=$actionId mode=$mode")

                if (termuxCmd.isNotBlank() && (mode == "termux" || mode == "silent")) {
                    TermuxBridge.executeSilent(
                        context = context,
                        executable = "/data/data/com.termux/files/usr/bin/bash",
                        arguments = arrayOf("-c", termuxCmd)
                    )
                    return
                }

                if (shizukuCmd.isNotBlank() && (mode == "shizuku" || mode == "silent")) {
                    val pendingResult = goAsync()
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            ShizukuBridge.initListeners(context)
                            ShizukuBridge.executeCommand(shizukuCmd)
                        } catch (e: Exception) {
                            Log.e(TAG, "Widget hotspot Shizuku command error", e)
                        } finally {
                            try { pendingResult.finish() } catch (_: Exception) {}
                        }
                    }
                    return
                }

                if (mode == "silent") return

                val resolvedTarget = resolveTargetAppUrl(context, rawTargetApp).orEmpty()
                if (resolvedTarget.isBlank()) {
                    Log.w(TAG, "Widget hotspot has no targetApp for action=$actionId")
                    return
                }

                if (termuxCmd.isNotBlank()) {
                    TermuxBridge.executeSilent(
                        context = context,
                        executable = "/data/data/com.termux/files/usr/bin/bash",
                        arguments = arrayOf("-c", termuxCmd)
                    )
                }

                val payload = MiniAppActionPayload(
                    actionId = actionId,
                    replyText = "",
                    notificationId = -1,
                    widgetId = widgetId,
                    source = "widget",
                    dataJson = dataJson,
                    appPath = resolvedTarget,
                    appTitle = targetTitle
                )

                // Fast path: if the MiniApp WebView is already live, dispatch in <5ms with zero extra WebView boot
                if (LiveMiniAppHostRegistry.dispatchActionToLiveWebView(resolvedTarget, payload.toEventJsonString())) {
                    return
                }

                val pendingResult = goAsync()
                HeadlessMiniAppRunner.runAction(
                    context = context,
                    payload = payload,
                    timeoutMs = HeadlessMiniAppRunner.DEFAULT_TIMEOUT_MS,
                    onComplete = {
                        try { pendingResult.finish() } catch (_: Exception) {}
                    }
                )
            }

            ACTION_WIDGET_BUTTON -> {
                if (!isTrustedInternalIntent(context, intent)) {
                    Log.w(TAG, "Rejected untrusted external ACTION_WIDGET_BUTTON broadcast")
                    return
                }
                val termuxCmd = intent.getStringExtra("termuxCommand").orEmpty()
                val shizukuCmd = intent.getStringExtra("shizukuCommand").orEmpty()

                if (termuxCmd.isNotBlank()) {
                    TermuxBridge.executeSilent(
                        context = context,
                        executable = "/data/data/com.termux/files/usr/bin/bash",
                        arguments = arrayOf("-c", termuxCmd)
                    )
                    Toast.makeText(context, "Running Termux widget command…", Toast.LENGTH_SHORT).show()
                } else if (shizukuCmd.isNotBlank()) {
                    val pendingResult = goAsync()
                    CoroutineScope(Dispatchers.IO).launch {
                        try {
                            val resJson = ShizukuBridge.executeCommand(shizukuCmd)
                            val obj = JSONObject(resJson)
                            val stdout = obj.optString("stdout", "").trim()
                            if (stdout.isNotEmpty()) {
                                val updateIntent = Intent().apply {
                                    putExtra("line1", stdout.lines().firstOrNull() ?: stdout)
                                    if (stdout.lines().size > 1) {
                                        putExtra("line2", stdout.lines().drop(1).joinToString(" "))
                                    }
                                }
                                updateAllWidgets(context, updateIntent)
                            } else {
                                updateAllWidgets(context, null)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Widget Shizuku command error", e)
                        } finally {
                            try { pendingResult.finish() } catch (_: Exception) {}
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dedicated 4x1 Single-Row Strip Home Screen Widget Provider
 */
class MiniAppStripWidgetProvider : MiniAppWidgetProvider()

/**
 * Dedicated 1x1 / 2x2 Compact Home Screen Widget Provider
 */
class MiniAppCompactWidgetProvider : MiniAppWidgetProvider()
