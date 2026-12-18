package com.example.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import android.widget.Toast
import com.example.MainActivity
import com.example.R
import com.example.WebAppActivity
import com.example.bridge.HeadlessMiniAppRunner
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
    val canvasPath: String = "",
    val canvasData: String = "",
    val fullBleed: Boolean = true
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
            if (canvasPath.isNotBlank()) put("canvasPath", canvasPath)
            if (canvasData.isNotBlank()) put("canvasData", canvasData)
            put("fullBleed", fullBleed)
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
        const val ACTION_UPDATE_WIDGET_ALT2 = "com.example.miniapprunner.UPDATE_WIDGET"
        const val ACTION_WIDGET_BUTTON = "com.omer.miniapprunner.WIDGET_BUTTON_ACTION"
        const val ACTION_WIDGET_HOTSPOT = "com.omer.miniapprunner.WIDGET_HOTSPOT_ACTION"
        const val ACTION_WIDGET_PINNED = "com.omer.miniapprunner.WIDGET_PINNED"
        const val EXTRA_MANUAL_REFRESH = "extra_manual_refresh"

        const val KEY_PENDING_PIN_APP = "pending_pinned_app"
        const val KEY_PENDING_PIN_CONFIG = "pending_pinned_config"
        const val KEY_PENDING_PIN_TIME = "pending_pinned_time"

        val DEFAULT_WIDGET_DIR: File
            get() = File(DirectoryScanner.DEFAULT_DIR, "widgets")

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

            val customConfigPath = intent?.getStringExtra("configPath")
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
            copyExtra("canvasPath", "canvasPath", "canvasFile")
            copyExtra("canvasData", "canvasData", "canvas", "base64Canvas")

            if (intent.hasExtra("fullBleed")) {
                baseJson.put("fullBleed", intent.getBooleanExtra("fullBleed", true))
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
                canvasPath = json.optString("canvasPath", json.optString("canvasFile", "")),
                canvasData = json.optString("canvasData", json.optString("canvas", "")),
                fullBleed = json.optBoolean("fullBleed", true)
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
        fun pinAppWidget(
            context: Context,
            appNameOrPath: String,
            isCompact: Boolean = false,
            initialConfigJson: String? = null
        ): Boolean {
            val appWidgetManager = AppWidgetManager.getInstance(context)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !appWidgetManager.isRequestPinAppWidgetSupported) {
                return false
            }

            val providerComponent = ComponentName(
                context,
                if (isCompact) MiniAppCompactWidgetProvider::class.java else MiniAppWidgetProvider::class.java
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

        fun updateAllWidgets(context: Context, intent: Intent? = null) {
            val appWidgetManager = AppWidgetManager.getInstance(context)

            val fullIds = appWidgetManager.getAppWidgetIds(
                ComponentName(context, MiniAppWidgetProvider::class.java)
            )
            for (id in fullIds) {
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

            val compactIds = appWidgetManager.getAppWidgetIds(
                ComponentName(context, MiniAppCompactWidgetProvider::class.java)
            )
            for (id in compactIds) {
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

        fun updateSingleWidget(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetId: Int,
            config: WidgetConfig,
            options: Bundle?,
            forceCompact: Boolean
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
                    for (sz in sizes) {
                        val wDp = sz.width.roundToInt().coerceAtLeast(60)
                        val hDp = sz.height.roundToInt().coerceAtLeast(60)
                        val compact = forceCompact || wDp < 150 || hDp < 85
                        sizeMap[sz] = buildWidgetRemoteViews(
                            context = context,
                            appWidgetId = appWidgetId,
                            config = config,
                            widthDp = wDp,
                            heightDp = hDp,
                            isCompact = compact
                        )
                    }
                    if (sizeMap.isNotEmpty()) {
                        appWidgetManager.updateAppWidget(appWidgetId, RemoteViews(sizeMap))
                        return
                    }
                }
            }

            val minWidthDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 280) ?: 280
            val minHeightDp = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 130) ?: 130
            val isCompact = forceCompact || minWidthDp < 150 || minHeightDp < 85

            val views = buildWidgetRemoteViews(
                context = context,
                appWidgetId = appWidgetId,
                config = config,
                widthDp = minWidthDp,
                heightDp = minHeightDp,
                isCompact = isCompact
            )
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        internal fun buildWidgetRemoteViews(
            context: Context,
            appWidgetId: Int,
            config: WidgetConfig,
            widthDp: Int,
            heightDp: Int,
            isCompact: Boolean
        ): RemoteViews {
            val density = context.resources.displayMetrics.density.coerceIn(1.5f, 3.0f)
            val canvasWidthPx = (widthDp * density).toInt().coerceIn(320, 1200)
            val canvasHeightPx = (heightDp * density).toInt().coerceIn(180, 900)

            val layoutId = if (isCompact) R.layout.widget_miniapp_compact else R.layout.widget_miniapp
            val views = RemoteViews(context.packageName, layoutId)

            // 1. Render 100% Full-Bleed Canvas Bitmap or Minimal Card Fallback
            val canvasBitmap = WidgetCanvasEngine.renderWidgetCanvasBitmap(
                context = context,
                config = config,
                widthPx = canvasWidthPx,
                heightPx = canvasHeightPx,
                isCompact = isCompact
            )
            views.setImageViewBitmap(R.id.widget_canvas_view, canvasBitmap)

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

            // 3. Multi-Button Interactive Hotspots Overlay (static slots + setViewPadding for full OEM compatibility)
            val hotspots = WidgetCanvasEngine.parseHotspots(config.hotspotsJson)
            val hotspotWrapIds = intArrayOf(
                R.id.widget_hotspot_wrap_0, R.id.widget_hotspot_wrap_1,
                R.id.widget_hotspot_wrap_2, R.id.widget_hotspot_wrap_3,
                R.id.widget_hotspot_wrap_4, R.id.widget_hotspot_wrap_5,
                R.id.widget_hotspot_wrap_6, R.id.widget_hotspot_wrap_7
            )
            val hotspotBtnIds = intArrayOf(
                R.id.widget_hotspot_btn_0, R.id.widget_hotspot_btn_1,
                R.id.widget_hotspot_btn_2, R.id.widget_hotspot_btn_3,
                R.id.widget_hotspot_btn_4, R.id.widget_hotspot_btn_5,
                R.id.widget_hotspot_btn_6, R.id.widget_hotspot_btn_7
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
                val minTouchPx = (24 * realDensity).roundToInt()

                val activeCount = minOf(hotspots.size, hotspotWrapIds.size)
                for (index in 0 until activeCount) {
                    val hs = hotspots[index]
                    val wrapId = hotspotWrapIds[index]
                    val btnId = hotspotBtnIds[index]

                    val leftPx = (hs.xFrac * totalWidthPx).roundToInt()
                        .coerceIn(0, (totalWidthPx - minTouchPx).coerceAtLeast(0))
                    val topPx = (hs.yFrac * totalHeightPx).roundToInt()
                        .coerceIn(0, (totalHeightPx - minTouchPx).coerceAtLeast(0))
                    val wPx = (hs.wFrac * totalWidthPx).roundToInt()
                        .coerceIn(minTouchPx, (totalWidthPx - leftPx).coerceAtLeast(minTouchPx))
                    val hPx = (hs.hFrac * totalHeightPx).roundToInt()
                        .coerceIn(minTouchPx, (totalHeightPx - topPx).coerceAtLeast(minTouchPx))
                    val rightPx = (totalWidthPx - leftPx - wPx).coerceAtLeast(0)
                    val bottomPx = (totalHeightPx - topPx - hPx).coerceAtLeast(0)

                    views.setViewVisibility(wrapId, View.VISIBLE)
                    views.setViewPadding(wrapId, leftPx, topPx, rightPx, bottomPx)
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

            return views
        }

        private fun createHotspotPendingIntent(
            context: Context,
            appWidgetId: Int,
            config: WidgetConfig,
            hotspot: WidgetHotspot,
            index: Int
        ): PendingIntent {
            val reqCode = abs((appWidgetId * 97 + index * 13 + hotspot.id.hashCode())) % 800_000 + 100_000
            val effectiveTargetApp = hotspot.targetApp.ifBlank { config.targetApp }
            val effectiveTitle = config.targetTitle.ifBlank { config.title }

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
                forceCompact = this is MiniAppCompactWidgetProvider
            )
        }
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val edit = prefs.edit()
        for (id in appWidgetIds) {
            edit.remove("widget_app_$id")
            edit.remove("widget_config_$id")
            edit.remove("widget_mode_$id")
            edit.remove("dock_active_app_$id")
        }
        edit.apply()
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
            forceCompact = this is MiniAppCompactWidgetProvider
        )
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
                WidgetCanvasEngine.invalidateCachesForApp(targetApp)
                updateAllWidgets(context, intent)
                if (intent.getBooleanExtra(EXTRA_MANUAL_REFRESH, false)) {
                    Toast.makeText(context, "Widget Refreshed", Toast.LENGTH_SHORT).show()
                }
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
                    updateSingleWidget(
                        context = context,
                        appWidgetManager = appWidgetManager,
                        appWidgetId = widgetId,
                        config = config,
                        options = options,
                        forceCompact = this is MiniAppCompactWidgetProvider
                    )
                }
            }

            ACTION_WIDGET_HOTSPOT -> {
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
                            pendingResult.finish()
                        }
                    }
                }
            }
        }
    }
}

/**
 * Dedicated 1x1 / 2x2 Compact Home Screen Widget Provider
 */
class MiniAppCompactWidgetProvider : MiniAppWidgetProvider()
