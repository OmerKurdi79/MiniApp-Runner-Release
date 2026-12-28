package com.example.widget

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioManager
import android.os.BatteryManager
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import android.util.Base64
import android.util.Log
import com.example.scanner.DirectoryScanner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.util.LruCache
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class WidgetHotspot(
    val id: String,
    val label: String = "",
    val xFrac: Float,
    val yFrac: Float,
    val wFrac: Float,
    val hFrac: Float,
    val mode: String = "headless",
    val termuxCommand: String = "",
    val shizukuCommand: String = "",
    val targetApp: String = "",
    val dataJson: String = "",
    val intentUri: String = ""
)

object WidgetCanvasEngine {
    private const val TAG = "WidgetCanvasEngine"
    private const val MAX_BITMAP_CACHE_KB = 12 * 1024 // 12 MB bounded LRU cache
    private val canvasBitmapCache = object : LruCache<String, Bitmap>(MAX_BITMAP_CACHE_KB) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun invalidateCachesForApp(appFolder: String? = null) {
        if (appFolder.isNullOrBlank()) {
            canvasBitmapCache.evictAll()
        } else {
            val prefix = appFolder.lowercase(Locale.ROOT)
            val snapshotKeys = canvasBitmapCache.snapshot().keys
            for (k in snapshotKeys) {
                if (k.lowercase(Locale.ROOT).contains(prefix)) {
                    canvasBitmapCache.remove(k)
                }
            }
        }
    }

    /**
     * Parses `hotspots` (or `actions`) JSON array from `widget.json` / `UPDATE_WIDGET` into
     * normalized 0f..1f bounding boxes. Supports:
     * - Percentage strings (`"25%"`)
     * - Explicit `"unit": "percent"` / `"percent": true` (0..100)
     * - Explicit `"unit": "normalized"` / `"normalized": true` (0..1000)
     * - Auto-detected `0..1` fractions, `0..100` percentages, or `0..1000` normalized coordinates
     */
    fun parseHotspots(hotspotsJson: String): List<WidgetHotspot> {
        val trimmed = hotspotsJson.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("[")) return emptyList()
        return try {
            val arr = JSONArray(trimmed)
            val count = min(arr.length(), 16)
            if (count <= 0) return emptyList()

            // First pass: detect array-wide numeric scale for unlabelled numeric coordinates
            var maxNumeric = 0f
            var hasNumeric = false
            for (i in 0 until count) {
                val obj = arr.optJSONObject(i) ?: continue
                for (k in listOf("x", "y", "w", "h", "width", "height")) {
                    val raw = obj.opt(k)
                    if (raw is Number) {
                        hasNumeric = true
                        val v = raw.toFloat()
                        if (v > maxNumeric) maxNumeric = v
                    }
                }
            }
            val inferredScale = when {
                !hasNumeric -> 1000f
                maxNumeric > 100f -> 1000f
                maxNumeric <= 1.0f && maxNumeric > 0f -> 1f
                else -> 100f
            }

            fun resolveFraction(obj: JSONObject, primaryKey: String, altKey: String?, fallback: Float): Float {
                val key = when {
                    obj.has(primaryKey) -> primaryKey
                    altKey != null && obj.has(altKey) -> altKey
                    else -> return fallback
                }
                val raw = obj.opt(key) ?: return fallback
                if (raw is String) {
                    val s = raw.trim()
                    if (s.endsWith("%")) {
                        val pct = s.removeSuffix("%").trim().toFloatOrNull() ?: return fallback
                        return pct / 100f
                    }
                    val num = s.toFloatOrNull() ?: return fallback
                    return applyScale(obj, num, inferredScale)
                }
                val num = obj.optDouble(key, Double.NaN).toFloat()
                if (num.isNaN()) return fallback
                return applyScale(obj, num, inferredScale)
            }

            val result = mutableListOf<WidgetHotspot>()
            for (i in 0 until count) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "hotspot_$i").ifBlank { "hotspot_$i" }
                val label = obj.optString("label", obj.optString("title", id))
                val rawX = resolveFraction(obj, "x", null, 0f)
                val rawY = resolveFraction(obj, "y", null, 0f)
                val rawW = resolveFraction(obj, "w", "width", 0.25f)
                val rawH = resolveFraction(obj, "h", "height", 0.25f)

                val xFrac = rawX.coerceIn(0f, 0.96f)
                val yFrac = rawY.coerceIn(0f, 0.96f)
                val wFrac = rawW.coerceIn(0.04f, (1f - xFrac).coerceAtLeast(0.04f))
                val hFrac = rawH.coerceIn(0.04f, (1f - yFrac).coerceAtLeast(0.04f))

                val termuxCmd = obj.optString("termuxCommand", obj.optString("termux", ""))
                val shizukuCmd = obj.optString("shizukuCommand", obj.optString("shizuku", ""))
                val intentUri = obj.optString(
                    "intent",
                    obj.optString("intentUri", obj.optString("url", obj.optString("uri", "")))
                ).trim()
                val rawMode = obj.optString("mode", "").trim().lowercase(Locale.ROOT)
                val mode = when {
                    rawMode.isNotBlank() -> rawMode
                    intentUri.isNotBlank() -> "intent"
                    termuxCmd.isNotBlank() -> "termux"
                    shizukuCmd.isNotBlank() -> "shizuku"
                    else -> "headless"
                }

                val targetApp = obj.optString("targetApp", obj.optString("appPath", ""))
                val rawData = obj.opt("data")
                val dataJson = when {
                    rawData == null || rawData == JSONObject.NULL -> ""
                    rawData is JSONObject || rawData is JSONArray -> rawData.toString()
                    else -> rawData.toString()
                }

                result.add(
                    WidgetHotspot(
                        id = id,
                        label = label,
                        xFrac = xFrac,
                        yFrac = yFrac,
                        wFrac = wFrac,
                        hFrac = hFrac,
                        mode = mode,
                        termuxCommand = termuxCmd,
                        shizukuCommand = shizukuCmd,
                        targetApp = targetApp,
                        dataJson = dataJson,
                        intentUri = intentUri
                    )
                )
            }
            result
        } catch (e: Exception) {
            Log.w(TAG, "Failed parsing widget hotspots", e)
            emptyList()
        }
    }

    private fun applyScale(obj: JSONObject, value: Float, inferredScale: Float): Float {
        val unit = obj.optString("unit", "").trim().lowercase(Locale.ROOT)
        return when {
            unit == "percent" || unit == "%" || obj.optBoolean("percent", false) -> value / 100f
            unit == "normalized" || unit == "1000" -> value / 1000f
            obj.has("normalized") -> if (obj.optBoolean("normalized", true)) value / 1000f else value / 100f
            else -> value / inferredScale
        }
    }

    /**
     * Purges any legacy dock.json file from disk so no obsolete dock artifacts remain.
     */
    fun cleanupLegacyDockFiles(context: Context) {
        try {
            val legacyDockFile = File(MiniAppWidgetProvider.DEFAULT_WIDGET_DIR, "dock.json")
            if (legacyDockFile.exists()) {
                legacyDockFile.delete()
            }
            val prefs = context.getSharedPreferences(MiniAppWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit()
                .remove("excluded_dock_apps_set")
                .remove("included_dock_apps_set")
                .remove("auto_include_new_apps_in_dock")
                .remove("global_active_dock_app")
                .apply()
        } catch (_: Exception) {}
    }

    fun saveBase64CanvasToApp(
        context: Context,
        appFolder: String,
        base64OrDataUrl: String,
        fileName: String = "canvas.png"
    ): File? {
        return try {
            val cleanBase64 = if (base64OrDataUrl.contains("base64,")) {
                base64OrDataUrl.substringAfter("base64,")
            } else {
                base64OrDataUrl
            }
            val bytes = Base64.decode(cleanBase64, Base64.DEFAULT)
            if (bytes.isEmpty()) return null

            val safeFileName = sanitizeCanvasFileName(fileName)
            val runnerPrefs = context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            val rootPath = runnerPrefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
                ?: DirectoryScanner.DEFAULT_DIR.absolutePath
            val cleanFolder = appFolder.trim()
            if (cleanFolder.contains('/') || cleanFolder.contains('\\') || cleanFolder == "." || cleanFolder == ".." || cleanFolder.contains("..")) {
                return null
            }
            val appDir = if (cleanFolder.isNotBlank()) {
                val rootDir = File(rootPath)
                val candidate = File(rootDir, cleanFolder)
                val rootPrefix = rootDir.canonicalPath.trimEnd(File.separatorChar) + File.separator
                if (!candidate.canonicalPath.startsWith(rootPrefix)) return null
                candidate
            } else {
                MiniAppWidgetProvider.DEFAULT_WIDGET_DIR
            }
            appDir.mkdirs()
            val outFile = File(appDir, safeFileName)
            val tmpFile = File(appDir, "$safeFileName.tmp")
            FileOutputStream(tmpFile).use { it.write(bytes) }
            if (!tmpFile.renameTo(outFile)) {
                FileOutputStream(outFile).use { it.write(bytes) }
                tmpFile.delete()
            }
            invalidateCachesForApp(cleanFolder)
            outFile
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "OOM saving base64 canvas image", e)
            null
        } catch (e: Exception) {
            Log.e(TAG, "Failed saving base64 canvas image", e)
            null
        }
    }

    internal fun sanitizeCanvasFileName(raw: String): String {
        val t = raw.trim().lowercase(Locale.ROOT)
        return when {
            t == "canvas_compact.png" || t == "compact" -> "canvas_compact.png"
            t == "canvas_strip.png" || t == "strip" -> "canvas_strip.png"
            t.matches(Regex("^canvas_widget_\\d{1,12}\\.png$")) -> t
            else -> "canvas.png"
        }
    }

    private fun containsRtlText(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            if (code in 0x0590..0x05FF ||
                code in 0x0600..0x06FF ||
                code in 0x0750..0x077F ||
                code in 0x08A0..0x08FF ||
                code in 0xFB50..0xFDFF ||
                code in 0xFE70..0xFEFF
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Renders the Dedicated Single-App Widget Bitmap:
     * 1. 100% Full-Bleed Canvas Rendering: If `canvas.png`, `widget.png`, `canvasData`, `canvasPath`, or `imagePath`
     *    is present, renders the bitmap edge-to-edge covering 100% of the widget canvas with zero letterboxing,
     *    zero dock margins, and zero forced UI overlays.
     * 2. Declarative Canvas Elements: If `"elements"` JSON array is explicitly passed, paints custom layers on the canvas.
     * 3. Minimal Fallback Layout: If only basic JSON text is provided, renders a clean, modern card with large
     *    readable typography and generous whitespace.
     */
    fun renderWidgetCanvasBitmap(
        context: Context,
        config: WidgetConfig,
        widthPx: Int,
        heightPx: Int,
        isCompact: Boolean,
        appWidgetId: Int = -1,
        isStrip: Boolean = false
    ): Bitmap = renderWidgetCanvasBitmapWithBounds(
        context = context,
        config = config,
        widthPx = widthPx,
        heightPx = heightPx,
        isCompact = isCompact,
        appWidgetId = appWidgetId,
        isStrip = isStrip
    ).first

    fun renderWidgetCanvasBitmapWithBounds(
        context: Context,
        config: WidgetConfig,
        widthPx: Int,
        heightPx: Int,
        isCompact: Boolean,
        appWidgetId: Int = -1,
        isStrip: Boolean = false
    ): Pair<Bitmap, RectF> {
        val safeW = widthPx.coerceIn(200, 1400)
        val safeH = heightPx.coerceIn(if (isStrip) 90 else 140, 1400)
        val density = context.resources.displayMetrics.density.coerceIn(1.0f, 4.0f)
        val cornerDp = if (config.cornerRadiusDp >= 0f) {
            config.cornerRadiusDp.coerceIn(0f, 44f)
        } else {
            if (isCompact) 20f else 22f
        }

        val output = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        var drawnRect = RectF(0f, 0f, safeW.toFloat(), safeH.toFloat())

        val layerBitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        try {
            val layerCanvas = Canvas(layerBitmap)
            val contentRect = RectF(0f, 0f, safeW.toFloat(), safeH.toFloat())

            val fullBleedBitmap = resolveFullBleedCanvasBitmap(config, safeW, safeH, isCompact, appWidgetId, isStrip)
            val hasCustomElements = config.elementsJson.isNotBlank() && config.elementsJson.trim().startsWith("[")

            if (fullBleedBitmap != null) {
                // 1. 100% Crisp Full-Bleed Canvas Rendering (auto preserves aspect ratio without stretch or crop!)
                drawnRect = drawFullBleedBitmap(layerCanvas, fullBleedBitmap, safeW, safeH, config.canvasScaleMode)
                if (hasCustomElements) {
                    drawDeclarativeElements(context, layerCanvas, config.elementsJson, safeW.toFloat(), safeH.toFloat(), config)
                }
            } else if (hasCustomElements) {
                // 2. Declarative JSON Canvas Layers
                drawMinimalBackground(layerCanvas, contentRect, config)
                drawDeclarativeElements(context, layerCanvas, config.elementsJson, safeW.toFloat(), safeH.toFloat(), config)
            } else {
                // 3. Minimal Typography Card Fallback (clean, modern card with large readable text and generous whitespace)
                drawMinimalTypographyCard(context, layerCanvas, safeW.toFloat(), safeH.toFloat(), config, isCompact)
            }

            // Clip smoothly to DP-aware corners tightly hugging the actual drawn card bounds
            val clipTarget = if (fullBleedBitmap != null && !hasCustomElements) drawnRect else contentRect
            val cornerRadius = (cornerDp * density).coerceIn(0f, min(clipTarget.width(), clipTarget.height()) / 2f)
            val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
            if (cornerRadius > 0.5f) {
                canvas.drawRoundRect(clipTarget, cornerRadius, cornerRadius, clipPaint)
            } else {
                canvas.drawRect(clipTarget, clipPaint)
            }
            clipPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            canvas.drawBitmap(layerBitmap, 0f, 0f, clipPaint)

            // Only draw a subtle card border on minimal fallback cards (never draw forced borders over full-bleed canvas bitmaps)
            if (fullBleedBitmap == null) {
                val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2f
                    color = Color.parseColor("#1E293B")
                }
                val insetRect = RectF(1f, 1f, safeW - 1f, safeH - 1f)
                canvas.drawRoundRect(insetRect, cornerRadius, cornerRadius, borderPaint)
            }
        } finally {
            layerBitmap.recycle()
        }

        return Pair(output, drawnRect)
    }

    /**
     * Computes the exact destination rectangle for `scaleMode` (`auto`, `cover`, `fit`, `fill`).
     * `auto` maps directly edge-to-edge only when aspect ratios are within 6% (no visible distortion);
     * otherwise fits centered preserving exact 1:1 sharpness and keeping all edge buttons uncropped.
     */
    internal fun computeContentRect(
        srcW: Int,
        srcH: Int,
        dstW: Int,
        dstH: Int,
        scaleMode: String = "auto"
    ): RectF {
        val sw = srcW.toFloat().coerceAtLeast(1f)
        val sh = srcH.toFloat().coerceAtLeast(1f)
        val tw = dstW.toFloat().coerceAtLeast(1f)
        val th = dstH.toFloat().coerceAtLeast(1f)
        val mode = scaleMode.trim().lowercase(Locale.ROOT)
        val srcRatio = sw / sh
        val dstRatio = tw / th
        val nearMatch = kotlin.math.abs(srcRatio - dstRatio) / dstRatio <= 0.06f

        return when {
            mode == "fill" || (mode != "cover" && mode != "fit" && nearMatch) -> {
                RectF(0f, 0f, tw, th)
            }
            mode == "cover" -> {
                val scale = max(tw / sw, th / sh)
                val scaledW = sw * scale
                val scaledH = sh * scale
                val left = (tw - scaledW) / 2f
                val top = (th - scaledH) / 2f
                RectF(left, top, left + scaledW, top + scaledH)
            }
            else -> {
                val scale = min(tw / sw, th / sh)
                val scaledW = sw * scale
                val scaledH = sh * scale
                val left = (tw - scaledW) / 2f
                val top = (th - scaledH) / 2f
                RectF(left, top, left + scaledW, top + scaledH)
            }
        }
    }

    private fun drawFullBleedBitmap(
        canvas: Canvas,
        src: Bitmap,
        dstW: Int,
        dstH: Int,
        scaleMode: String = "auto"
    ): RectF {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val srcRect = Rect(0, 0, src.width, src.height)
        val dstRect = computeContentRect(src.width, src.height, dstW, dstH, scaleMode)
        canvas.drawBitmap(src, srcRect, dstRect, paint)
        return RectF(
            dstRect.left.coerceIn(0f, dstW.toFloat()),
            dstRect.top.coerceIn(0f, dstH.toFloat()),
            dstRect.right.coerceIn(0f, dstW.toFloat()),
            dstRect.bottom.coerceIn(0f, dstH.toFloat())
        )
    }

    private fun resolveFullBleedCanvasBitmap(
        config: WidgetConfig,
        targetW: Int,
        targetH: Int,
        isCompact: Boolean,
        appWidgetId: Int = -1,
        isStrip: Boolean = false
    ): Bitmap? {
        val maxDim = max(targetW, targetH)
        val appDir = resolveTargetAppDir(config.targetApp)

        // 1. Per-widget-ID custom canvas (highest specificity)
        if (appWidgetId >= 0 && appDir != null && appDir.exists()) {
            val perWidgetFile = File(appDir, "canvas_widget_$appWidgetId.png")
            if (perWidgetFile.exists() && perWidgetFile.canRead()) {
                decodeBitmapSafe(perWidgetFile.absolutePath, maxDim)?.let { return it }
            }
        }

        // 2. Strip-specific canvas slot (when rendering 4x1 wide bars)
        if (isStrip) {
            if (config.canvasStripData.isNotBlank()) {
                decodeBitmapSafe(config.canvasStripData, maxDim)?.let { return it }
            }
            if (config.canvasStripPath.isNotBlank()) {
                decodeBitmapSafe(config.canvasStripPath, maxDim)?.let { return it }
            }
            if (appDir != null && appDir.exists()) {
                val stripFile = File(appDir, "canvas_strip.png")
                if (stripFile.exists() && stripFile.canRead()) {
                    decodeBitmapSafe(stripFile.absolutePath, maxDim)?.let { return it }
                }
            }
        }

        // 3. Compact-specific canvas slot (when rendering 1x1 / 2x2)
        if (isCompact) {
            if (config.canvasCompactData.isNotBlank()) {
                decodeBitmapSafe(config.canvasCompactData, maxDim)?.let { return it }
            }
            if (config.canvasCompactPath.isNotBlank()) {
                decodeBitmapSafe(config.canvasCompactPath, maxDim)?.let { return it }
            }
            if (appDir != null && appDir.exists()) {
                val compactFile = File(appDir, "canvas_compact.png")
                if (compactFile.exists() && compactFile.canRead()) {
                    decodeBitmapSafe(compactFile.absolutePath, maxDim)?.let { return it }
                }
            }
        }

        // 3. Explicit canvasData / canvasPath / imagePath
        if (config.canvasData.isNotBlank()) {
            decodeBitmapSafe(config.canvasData, maxDim)?.let { return it }
        }
        if (config.canvasPath.isNotBlank()) {
            decodeBitmapSafe(config.canvasPath, maxDim)?.let { return it }
        }
        if (config.imagePath.isNotBlank()) {
            decodeBitmapSafe(config.imagePath, maxDim)?.let { return it }
        }

        // 4. Automatic `<app_folder>/canvas.png` or `widget.png`
        if (appDir != null && appDir.exists()) {
            for (name in listOf("canvas.png", "widget.png", "widget_canvas.png")) {
                val candidate = File(appDir, name)
                if (candidate.exists() && candidate.canRead()) {
                    decodeBitmapSafe(candidate.absolutePath, maxDim)?.let { return it }
                }
            }
        }
        return null
    }

    private fun resolveTargetAppDir(rawTargetApp: String): File? {
        if (rawTargetApp.isBlank()) return null
        val clean = rawTargetApp.removePrefix("file://").substringBefore("?").substringBefore("#")
        val f = File(clean)
        return if (f.isDirectory) f else f.parentFile
    }

    private fun drawMinimalBackground(canvas: Canvas, rect: RectF, config: WidgetConfig) {
        val bgStart = parseColorSafe(config.bgColor, Color.parseColor("#0B1120"))
        val bgEnd = parseColorSafe(config.bgGradientEnd.ifBlank { config.bgColor }, bgStart)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, rect.width(), rect.height(),
                bgStart, bgEnd, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(rect, bgPaint)
    }

    /**
     * Minimal Fallback Layout:
     * When a MiniApp only passes basic JSON text, renders a clean, modern card with large readable
     * typography and generous whitespace instead of a crowded dashboard.
     */
    private data class NativeLiveSnapshot(
        val batteryPct: Int,
        val tempC: Double,
        val voltageV: Double,
        val charging: Boolean,
        val ramPct: Int,
        val ramUsedGb: Double,
        val ramTotalGb: Double,
        val volumePct: Int,
        val time24: String,
        val time12: String,
        val dateIso: String,
        val weekday: String
    )

    private fun readNativeLiveSnapshot(context: Context): NativeLiveSnapshot {
        val batIntent = runCatching {
            context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val rawLvl = batIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batPct = if (rawLvl >= 0 && scale > 0) (rawLvl * 100) / scale else 0
        val rawTemp = batIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val tempC = rawTemp / 10.0
        val voltV = (batIntent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0) / 1000.0
        val status = batIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN)
            ?: BatteryManager.BATTERY_STATUS_UNKNOWN
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val total = mi.totalMem.coerceAtLeast(1L)
        val used = (mi.totalMem - mi.availMem).coerceAtLeast(0L)
        val ramPct = ((used.toDouble() * 100.0) / total.toDouble()).roundToInt().coerceIn(0, 100)
        val ramUsedGb = used.toDouble() / 1_073_741_824.0
        val ramTotalGb = mi.totalMem.toDouble() / 1_073_741_824.0

        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val volMax = audio?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 1
        val volCur = audio?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
        val volPct = ((volCur.toDouble() / volMax.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)

        val now = Date()
        return NativeLiveSnapshot(
            batteryPct = batPct,
            tempC = tempC,
            voltageV = voltV,
            charging = charging,
            ramPct = ramPct,
            ramUsedGb = ramUsedGb,
            ramTotalGb = ramTotalGb,
            volumePct = volPct,
            time24 = SimpleDateFormat("HH:mm", Locale.US).format(now),
            time12 = SimpleDateFormat("hh:mm", Locale.US).format(now),
            dateIso = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now),
            weekday = SimpleDateFormat("EEEE", Locale.getDefault()).format(now)
        )
    }

    private fun resolveNativeTokens(raw: String, snap: NativeLiveSnapshot): String {
        if (!raw.contains("{{")) return raw
        return raw
            .replace("{{battery}}", snap.batteryPct.toString())
            .replace("{{batteryPct}}", "${snap.batteryPct}%")
            .replace("{{tempC}}", String.format(Locale.US, "%.1f", snap.tempC))
            .replace("{{voltageV}}", String.format(Locale.US, "%.2f", snap.voltageV))
            .replace("{{charging}}", if (snap.charging) "1" else "0")
            .replace("{{ramPct}}", snap.ramPct.toString())
            .replace("{{ramUsedGb}}", String.format(Locale.US, "%.1f", snap.ramUsedGb))
            .replace("{{ramTotalGb}}", String.format(Locale.US, "%.0f", snap.ramTotalGb))
            .replace("{{volumePct}}", snap.volumePct.toString())
            .replace("{{volume}}", snap.volumePct.toString())
            .replace("{{time}}", snap.time24)
            .replace("{{time12}}", snap.time12)
            .replace("{{date}}", snap.dateIso)
            .replace("{{weekday}}", snap.weekday)
    }

    private fun resolveNumericOrToken(el: JSONObject, key: String, fallbackKey: String?, defaultVal: Float, snap: NativeLiveSnapshot): Float {
        val raw = when {
            el.has(key) -> el.opt(key)
            fallbackKey != null && el.has(fallbackKey) -> el.opt(fallbackKey)
            else -> return defaultVal
        }
        if (raw is String) {
            val resolved = resolveNativeTokens(raw, snap).trim().removeSuffix("%").trim()
            return resolved.toFloatOrNull() ?: defaultVal
        }
        val d = when {
            el.has(key) -> el.optDouble(key, Double.NaN)
            fallbackKey != null -> el.optDouble(fallbackKey, Double.NaN)
            else -> Double.NaN
        }
        return if (d.isNaN()) defaultVal else d.toFloat()
    }

    private fun drawMinimalTypographyCard(
        context: Context,
        canvas: Canvas,
        w: Float,
        h: Float,
        config: WidgetConfig,
        isCompact: Boolean
    ) {
        val rect = RectF(0f, 0f, w, h)
        drawMinimalBackground(canvas, rect, config)
        val needsSnap = config.title.contains("{{") || config.line1.contains("{{") ||
            config.line2.contains("{{") || config.line3.contains("{{") || config.status.contains("{{")
        val snap = if (needsSnap) readNativeLiveSnapshot(context) else null
        fun tok(s: String): String = if (snap != null) resolveNativeTokens(s, snap) else s
        val effTitle = tok(config.title)
        val effLine1 = tok(config.line1)
        val effLine2 = tok(config.line2)
        val effLine3 = tok(config.line3)
        val effStatus = tok(config.status)

        val accentColor = parseColorSafe(config.accentColor, Color.parseColor("#00D2B4"))
        val statusColor = parseColorSafe(config.statusColor, accentColor)
        val titleColor = parseColorSafe(config.titleColor, Color.parseColor("#94A3B8"))
        val line1Color = parseColorSafe(config.line1Color, Color.WHITE)
        val line2Color = parseColorSafe(config.line2Color, Color.parseColor("#CBD5E1"))
        val line3Color = parseColorSafe(config.line3Color, Color.parseColor("#64748B"))

        if (isCompact) {
            val pad = w * 0.12f
            val availW = (w - pad * 2).coerceAtLeast(40f)

            // Subtle top label
            val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = titleColor
                textSize = min(w, h) * 0.095f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val safeTitle = TextUtils.ellipsize(effTitle.uppercase(Locale.US), titlePaint, availW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(safeTitle, pad, pad + titlePaint.textSize, titlePaint)

            // Large readable primary text in center
            val mainPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = line1Color
                textSize = min(w, h) * 0.16f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val primaryText = effLine1.ifBlank { effTitle }
            drawMultilineText(
                canvas = canvas,
                text = primaryText,
                paint = mainPaint,
                x = pad,
                y = h * 0.36f,
                maxWidth = availW.toInt(),
                maxLines = 2
            )

            // Minimal status dot + label at bottom
            if (effStatus.isNotBlank()) {
                val dotR = min(w, h) * 0.028f
                val bottomY = h - pad
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = statusColor }
                canvas.drawCircle(pad + dotR, bottomY - dotR * 1.2f, dotR, dotPaint)

                val stPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = statusColor
                    textSize = min(w, h) * 0.085f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                canvas.drawText(effStatus, pad + dotR * 3.2f, bottomY, stPaint)
            }
            return
        }

        // Standard 4x2 / Resizable Minimal Card with Generous Whitespace
        val padX = w * 0.075f
        val padY = h * 0.14f
        val availW = (w - padX * 2).coerceAtLeast(80f)

        // Top row: Small clean app title on left + minimal status dot/text on right
        val headerPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = titleColor
            textSize = h * 0.078f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            letterSpacing = 0.04f
        }
        val headerY = padY + headerPaint.textSize

        var headerMaxW = availW
        if (effStatus.isNotBlank()) {
            val statusPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = statusColor
                textSize = h * 0.072f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val statusLabel = effStatus.uppercase(Locale.US)
            val statusW = statusPaint.measureText(statusLabel)
            val dotR = h * 0.02f
            val rightX = w - padX
            canvas.drawText(statusLabel, rightX - statusW, headerY, statusPaint)

            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = statusColor }
            val dotCy = headerY - (statusPaint.descent() + statusPaint.ascent()) / 2f
            canvas.drawCircle(rightX - statusW - dotR * 2.5f, dotCy, dotR, dotPaint)
            headerMaxW = (availW - statusW - dotR * 6f).coerceAtLeast(60f)
        }

        val safeTitle = TextUtils.ellipsize(effTitle.uppercase(Locale.US), headerPaint, headerMaxW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(safeTitle, padX, headerY, headerPaint)

        // Center Hero Typography (Line 1)
        val primaryText = effLine1.ifBlank { effTitle }
        val line1Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = line1Color
            textSize = if (primaryText.length <= 18) h * 0.185f else h * 0.145f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyTop = headerY + h * 0.09f
        val line1Height = drawMultilineText(
            canvas = canvas,
            text = primaryText,
            paint = line1Paint,
            x = padX,
            y = bodyTop,
            maxWidth = availW.toInt(),
            maxLines = 2
        )

        // Secondary subtitle (Line 2) with generous breathing room
        if (effLine2.isNotBlank()) {
            val line2Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = line2Color
                textSize = h * 0.092f
            }
            drawMultilineText(
                canvas = canvas,
                text = effLine2,
                paint = line2Paint,
                x = padX,
                y = bodyTop + line1Height + h * 0.045f,
                maxWidth = availW.toInt(),
                maxLines = 2
            )
        }

        // Subtle footer caption (Line 3) at bottom-left if present
        if (effLine3.isNotBlank()) {
            val line3Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = line3Color
                textSize = h * 0.068f
            }
            val safeLine3 = TextUtils.ellipsize(effLine3, line3Paint, availW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(safeLine3, padX, h - padY * 0.75f, line3Paint)
        }
    }

    // =========================================================================
    // OPTIONAL DECLARATIVE JSON ELEMENTS PAINTER (`"elements"` / `"layers"`)
    // =========================================================================

    private fun drawDeclarativeElements(
        context: Context,
        canvas: Canvas,
        elementsJson: String,
        canvasW: Float,
        canvasH: Float,
        config: WidgetConfig
    ) {
        try {
            val arr = JSONArray(elementsJson)
            val snap = if (elementsJson.contains("{{")) readNativeLiveSnapshot(context) else null
            val defaultAccent = parseColorSafe(config.accentColor, Color.parseColor("#00D2B4"))

            for (i in 0 until arr.length()) {
                val el = arr.optJSONObject(i) ?: continue
                val type = el.optString("type", "text").lowercase(Locale.ROOT)

                when (type) {
                    "rect", "roundrect", "card", "box" -> {
                        val x = resolveCoordX(el, "x", canvasW, 0f)
                        val y = resolveCoordY(el, "y", canvasH, 0f)
                        val w = resolveCoordX(el, "w", canvasW, el.optDouble("width", 100.0).toFloat())
                        val h = resolveCoordY(el, "h", canvasH, el.optDouble("height", 60.0).toFloat())
                        val radius = resolveDim(el, "radius", canvasH, 16f)
                        val rectF = RectF(x, y, x + w, y + h)

                        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
                        val gradArr = el.optJSONArray("gradient") ?: el.optJSONArray("colors")
                        if (gradArr != null && gradArr.length() >= 2) {
                            val c1 = parseColorSafe(gradArr.optString(0), Color.parseColor("#1E293B"))
                            val c2 = parseColorSafe(gradArr.optString(1), Color.parseColor("#0F172A"))
                            fillPaint.shader = LinearGradient(x, y, x + w, y + h, c1, c2, Shader.TileMode.CLAMP)
                        } else {
                            fillPaint.color = parseColorSafe(el.optString("color", "#1E293B"), Color.parseColor("#1E293B"))
                        }
                        if (el.has("alpha")) {
                            fillPaint.alpha = (el.optDouble("alpha", 1.0) * 255).toInt().coerceIn(0, 255)
                        }
                        canvas.drawRoundRect(rectF, radius, radius, fillPaint)

                        val strokeColorStr = el.optString("strokeColor", "")
                        if (strokeColorStr.isNotBlank()) {
                            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                style = Paint.Style.STROKE
                                strokeWidth = resolveDim(el, "strokeWidth", canvasH, 2f)
                                color = parseColorSafe(strokeColorStr, defaultAccent)
                            }
                            canvas.drawRoundRect(rectF, radius, radius, strokePaint)
                        }
                    }

                    "circle", "arc", "ring", "dial", "gauge" -> {
                        val cx = if (el.has("cx")) resolveCoordX(el, "cx", canvasW, canvasW / 2f)
                        else resolveCoordX(el, "x", canvasW, canvasW / 2f)
                        val cy = if (el.has("cy")) resolveCoordY(el, "cy", canvasH, canvasH / 2f)
                        else resolveCoordY(el, "y", canvasH, canvasH / 2f)
                        val radius = resolveDim(el, "r", min(canvasW, canvasH), resolveDim(el, "radius", min(canvasW, canvasH), 60f))

                        if (type == "circle" && !el.has("progress") && !el.has("value")) {
                            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = parseColorSafe(el.optString("color", "#00D2B4"), defaultAccent)
                                val isStroke = el.optBoolean("stroke", false)
                                style = if (isStroke) Paint.Style.STROKE else Paint.Style.FILL
                                strokeWidth = resolveDim(el, "strokeWidth", canvasH, 4f)
                            }
                            canvas.drawCircle(cx, cy, radius, p)
                        } else {
                            val minVal = el.optDouble("min", 0.0).toFloat()
                            val maxVal = el.optDouble("max", 100.0).toFloat().coerceAtLeast(minVal + 1f)
                            val rawVal = if (snap != null) {
                                resolveNumericOrToken(el, "progress", "value", 50f, snap)
                            } else {
                                el.optDouble("progress", el.optDouble("value", 50.0)).toFloat()
                            }
                            val normalizedProgress = ((rawVal - minVal) / (maxVal - minVal) * 100f).coerceIn(0f, 100f)

                            val fillColor = parseColorSafe(el.optString("color", ""), defaultAccent)
                            val trackColor = parseColorSafe(el.optString("trackColor", "#22304A"), Color.parseColor("#22304A"))
                            val strokeW = resolveDim(el, "strokeWidth", min(canvasW, canvasH), radius * 0.2f)
                            val oval = RectF(cx - radius, cy - radius, cx + radius, cy + radius)

                            val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                style = Paint.Style.STROKE
                                strokeWidth = strokeW
                                strokeCap = Paint.Cap.ROUND
                                color = trackColor
                            }
                            canvas.drawArc(oval, 135f, 270f, false, trackPaint)

                            val sweep = (normalizedProgress / 100f) * 270f
                            if (sweep > 0.5f) {
                                val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                    style = Paint.Style.STROKE
                                    strokeWidth = strokeW
                                    strokeCap = Paint.Cap.ROUND
                                    color = fillColor
                                }
                                canvas.drawArc(oval, 135f, sweep, false, fillPaint)
                            }
                        }
                    }

                    "chart", "sparkline", "linechart", "barchart" -> {
                        val x = resolveCoordX(el, "x", canvasW, canvasW * 0.05f)
                        val y = resolveCoordY(el, "y", canvasH, canvasH * 0.2f)
                        val w = resolveCoordX(el, "w", canvasW, canvasW * 0.9f)
                        val h = resolveCoordY(el, "h", canvasH, canvasH * 0.6f)
                        val dataArr = el.optJSONArray("data") ?: el.optJSONArray("values")
                        val values = mutableListOf<Float>()
                        if (dataArr != null) {
                            for (j in 0 until dataArr.length()) {
                                values.add(dataArr.optDouble(j, 0.0).toFloat())
                            }
                        }
                        if (values.size >= 2) {
                            val chartColor = parseColorSafe(el.optString("color", ""), defaultAccent)
                            drawSimpleSparkline(canvas, RectF(x, y, x + w, y + h), values, chartColor)
                        }
                    }

                    "progressbar", "bar", "progress" -> {
                        val x = resolveCoordX(el, "x", canvasW, canvasW * 0.075f)
                        val y = resolveCoordY(el, "y", canvasH, canvasH * 0.5f)
                        val w = resolveCoordX(el, "w", canvasW, canvasW * 0.85f)
                        val h = resolveCoordY(el, "h", canvasH, 16f)
                        val progress = if (snap != null) {
                            resolveNumericOrToken(el, "progress", "value", 50f, snap).coerceIn(0f, 100f)
                        } else {
                            el.optDouble("progress", el.optDouble("value", 50.0)).toFloat().coerceIn(0f, 100f)
                        }
                        val radius = h / 2f

                        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = parseColorSafe(el.optString("trackColor", "#1E293B"), Color.parseColor("#1E293B"))
                        }
                        canvas.drawRoundRect(RectF(x, y, x + w, y + h), radius, radius, trackPaint)

                        val fillW = (w * (progress / 100f)).coerceAtLeast(if (progress > 0f) h else 0f)
                        if (fillW > 0f) {
                            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = parseColorSafe(el.optString("color", ""), defaultAccent)
                            }
                            canvas.drawRoundRect(RectF(x, y, x + fillW, y + h), radius, radius, fillPaint)
                        }
                    }

                    "line", "divider" -> {
                        val x1 = resolveCoordX(el, "x1", canvasW, resolveCoordX(el, "x", canvasW, 0f))
                        val y1 = resolveCoordY(el, "y1", canvasH, resolveCoordY(el, "y", canvasH, canvasH / 2f))
                        val x2 = resolveCoordX(el, "x2", canvasW, canvasW)
                        val y2 = resolveCoordY(el, "y2", canvasH, y1)
                        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            style = Paint.Style.STROKE
                            strokeWidth = resolveDim(el, "strokeWidth", canvasH, 2f)
                            color = parseColorSafe(el.optString("color", "#334155"), Color.parseColor("#334155"))
                            if (el.optBoolean("dashed", false)) {
                                pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
                            }
                        }
                        canvas.drawLine(x1, y1, x2, y2, linePaint)
                    }

                    "image", "icon", "bitmap" -> {
                        val x = resolveCoordX(el, "x", canvasW, 0f)
                        val y = resolveCoordY(el, "y", canvasH, 0f)
                        val w = resolveCoordX(el, "w", canvasW, canvasW)
                        val h = resolveCoordY(el, "h", canvasH, canvasH)
                        val radius = resolveDim(el, "radius", canvasH, 0f)
                        val rawSrc = el.optString("path", el.optString("src", el.optString("base64", "")))
                        val bmp = decodeBitmapSafe(rawSrc, maxOf(w.toInt(), h.toInt()).coerceAtLeast(64))
                        if (bmp != null) {
                            drawRoundedBitmap(canvas, bmp, RectF(x, y, x + w, y + h), radius)
                        }
                    }

                    else -> {
                        val rawText = el.optString("text", el.optString("value", ""))
                        val text = if (snap != null) resolveNativeTokens(rawText, snap) else rawText
                        if (text.isNotEmpty()) {
                            val x = resolveCoordX(el, "x", canvasW, canvasW * 0.075f)
                            val y = resolveCoordY(el, "y", canvasH, canvasH * 0.5f)
                            val fontSize = resolveDim(el, "size", canvasH, canvasH * 0.1f)
                            val weightStr = el.optString("weight", "normal").lowercase(Locale.ROOT)
                            val alignStr = el.optString("align", "left").lowercase(Locale.ROOT)

                            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = parseColorSafe(el.optString("color", "#FFFFFF"), Color.WHITE)
                                textSize = fontSize
                                typeface = when (weightStr) {
                                    "bold", "heavy", "black" -> Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                                    "mono", "monospace" -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                                    else -> Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
                                }
                                textAlign = when (alignStr) {
                                    "center", "middle" -> Paint.Align.CENTER
                                    "right", "end" -> Paint.Align.RIGHT
                                    else -> Paint.Align.LEFT
                                }
                            }
                            canvas.drawText(text, x, y, tp)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error rendering declarative canvas elements", e)
        }
    }

    private fun drawSimpleSparkline(canvas: Canvas, rect: RectF, values: List<Float>, lineColor: Int) {
        val minV = values.minOrNull() ?: 0f
        val maxV = values.maxOrNull() ?: 1f
        val span = (maxV - minV).takeIf { it > 0.0001f } ?: 1f

        val ptsX = FloatArray(values.size)
        val ptsY = FloatArray(values.size)
        for (i in values.indices) {
            ptsX[i] = rect.left + (i.toFloat() / (values.size - 1)) * rect.width()
            val norm = ((values[i] - minV) / span).coerceIn(0f, 1f)
            ptsY[i] = rect.bottom - norm * rect.height()
        }

        val linePath = Path()
        linePath.moveTo(ptsX[0], ptsY[0])
        for (i in 0 until values.size - 1) {
            val cx = (ptsX[i] + ptsX[i + 1]) / 2f
            linePath.cubicTo(cx, ptsY[i], cx, ptsY[i + 1], ptsX[i + 1], ptsY[i + 1])
        }

        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = lineColor
        }
        canvas.drawPath(linePath, strokePaint)
    }

    private fun drawMultilineText(
        canvas: Canvas,
        text: String,
        paint: TextPaint,
        x: Float,
        y: Float,
        maxWidth: Int,
        maxLines: Int
    ): Float {
        if (text.isBlank() || maxWidth <= 10) return 0f
        val dirHeuristic = if (containsRtlText(text)) {
            TextDirectionHeuristics.FIRSTSTRONG_RTL
        } else {
            TextDirectionHeuristics.FIRSTSTRONG_LTR
        }
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, maxWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(dirHeuristic)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false)
            .build()

        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    private fun drawRoundedBitmap(canvas: Canvas, src: Bitmap, dst: RectF, radius: Float) {
        val w = dst.width().toInt().coerceAtLeast(1)
        val h = dst.height().toInt().coerceAtLeast(1)
        if (radius <= 0.5f) {
            canvas.drawBitmap(src, Rect(0, 0, src.width, src.height), dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            return
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            val c = Canvas(out)
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val localRect = RectF(0f, 0f, w.toFloat(), h.toFloat())
            c.drawRoundRect(localRect, radius, radius, p)
            p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
            c.drawBitmap(src, Rect(0, 0, src.width, src.height), localRect, p)
            canvas.drawBitmap(out, dst.left, dst.top, null)
        } finally {
            out.recycle()
        }
    }

    private fun resolveCoordX(el: JSONObject, key: String, canvasW: Float, fallback: Float): Float {
        if (!el.has(key)) return fallback
        val raw = el.opt(key)
        if (raw is String && raw.endsWith("%")) {
            val pct = raw.removeSuffix("%").trim().toFloatOrNull() ?: return fallback
            return (pct / 100f) * canvasW
        }
        val num = el.optDouble(key, Double.NaN).toFloat()
        if (num.isNaN()) return fallback
        return if (el.optBoolean("normalized", true) && num in 0f..1000f) {
            (num / 1000f) * canvasW
        } else num
    }

    private fun resolveCoordY(el: JSONObject, key: String, canvasH: Float, fallback: Float): Float {
        if (!el.has(key)) return fallback
        val raw = el.opt(key)
        if (raw is String && raw.endsWith("%")) {
            val pct = raw.removeSuffix("%").trim().toFloatOrNull() ?: return fallback
            return (pct / 100f) * canvasH
        }
        val num = el.optDouble(key, Double.NaN).toFloat()
        if (num.isNaN()) return fallback
        return if (el.optBoolean("normalized", true) && num in 0f..1000f) {
            (num / 1000f) * canvasH
        } else num
    }

    private fun resolveDim(el: JSONObject, key: String, refSize: Float, fallback: Float): Float {
        if (!el.has(key)) return fallback
        val raw = el.opt(key)
        if (raw is String && raw.endsWith("%")) {
            val pct = raw.removeSuffix("%").trim().toFloatOrNull() ?: return fallback
            return (pct / 100f) * refSize
        }
        val num = el.optDouble(key, Double.NaN).toFloat()
        if (num.isNaN()) return fallback
        return if (el.optBoolean("normalized", false)) {
            (num / 1000f) * refSize
        } else num
    }

    private fun computeSafeInSampleSize(outW: Int, outH: Int, maxDimPx: Int): Int {
        var sample = 1
        val safeMax = maxDimPx.coerceAtLeast(128)
        // Never chop a widget canvas in half below maxDimPx (prevents blurry 480px upscaling!)
        while ((outW / (sample * 2)) >= safeMax && (outH / (sample * 2)) >= (safeMax / 2)) {
            sample *= 2
        }
        // Hard cap giant photos so memory stays lean on every device
        while ((outW / sample) > 2560 || (outH / sample) > 2560) {
            sample *= 2
        }
        return sample
    }

    fun decodeBitmapSafe(rawPathOrBase64: String, maxDimPx: Int): Bitmap? {
        val trimmed = rawPathOrBase64.trim()
        if (trimmed.isEmpty()) return null

        return try {
            if (trimmed.startsWith("data:image") || trimmed.length > 512) {
                val base64Part = if (trimmed.contains("base64,")) {
                    trimmed.substringAfter("base64,")
                } else {
                    trimmed
                }
                val bytes = Base64.decode(base64Part, Base64.DEFAULT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                val sample = computeSafeInSampleSize(bounds.outWidth, bounds.outHeight, maxDimPx)
                BitmapFactory.decodeByteArray(
                    bytes,
                    0,
                    bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            } else {
                val cleanPath = trimmed.removePrefix("file://")
                val file = if (cleanPath.startsWith("/")) {
                    File(cleanPath)
                } else {
                    File(MiniAppWidgetProvider.DEFAULT_WIDGET_DIR, cleanPath)
                }
                if (!file.exists() || !file.canRead()) return null

                val cacheKey = "${file.absolutePath}_${file.lastModified()}_$maxDimPx"
                canvasBitmapCache.get(cacheKey)?.let { if (!it.isRecycled) return it }

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                val sample = computeSafeInSampleSize(bounds.outWidth, bounds.outHeight, maxDimPx)
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val decoded = BitmapFactory.decodeFile(file.absolutePath, opts)
                if (decoded != null) {
                    canvasBitmapCache.put(cacheKey, decoded)
                }
                decoded
            }
        } catch (e: OutOfMemoryError) {
            Log.w(TAG, "decodeBitmapSafe OOM (maxDimPx=$maxDimPx)", e)
            null
        } catch (e: Exception) {
            Log.w(TAG, "decodeBitmapSafe failed (len=${rawPathOrBase64.length})", e)
            null
        }
    }

    fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            if (hex.isBlank()) fallback else Color.parseColor(hex.trim())
        } catch (_: Exception) {
            fallback
        }
    }
}
