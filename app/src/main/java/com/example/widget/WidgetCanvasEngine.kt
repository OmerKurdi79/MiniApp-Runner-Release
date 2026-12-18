package com.example.widget

import android.content.Context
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
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.Base64
import android.util.Log
import com.example.scanner.DirectoryScanner
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import android.util.LruCache
import kotlin.math.max
import kotlin.math.min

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
    val dataJson: String = ""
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
                val rawMode = obj.optString("mode", "").trim().lowercase(Locale.ROOT)
                val mode = when {
                    rawMode.isNotBlank() -> rawMode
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
                        dataJson = dataJson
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

    fun saveBase64CanvasToApp(context: Context, appFolder: String, base64OrDataUrl: String): File? {
        return try {
            val cleanBase64 = if (base64OrDataUrl.contains("base64,")) {
                base64OrDataUrl.substringAfter("base64,")
            } else {
                base64OrDataUrl
            }
            val bytes = Base64.decode(cleanBase64, Base64.DEFAULT)
            if (bytes.isEmpty()) return null

            val runnerPrefs = context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
            val rootPath = runnerPrefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
                ?: DirectoryScanner.DEFAULT_DIR.absolutePath
            val appDir = if (appFolder.isNotBlank()) {
                File(rootPath, appFolder)
            } else {
                MiniAppWidgetProvider.DEFAULT_WIDGET_DIR
            }
            appDir.mkdirs()
            val outFile = File(appDir, "canvas.png")
            FileOutputStream(outFile).use { it.write(bytes) }
            invalidateCachesForApp(appFolder)
            outFile
        } catch (e: Exception) {
            Log.e(TAG, "Failed saving base64 canvas image", e)
            null
        }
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
        isCompact: Boolean
    ): Bitmap {
        val safeW = widthPx.coerceIn(200, 1400)
        val safeH = heightPx.coerceIn(140, 1000)

        val output = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val cornerRadius = if (isCompact) 36f else 42f

        val layerBitmap = Bitmap.createBitmap(safeW, safeH, Bitmap.Config.ARGB_8888)
        try {
            val layerCanvas = Canvas(layerBitmap)
            val contentRect = RectF(0f, 0f, safeW.toFloat(), safeH.toFloat())

            val fullBleedBitmap = resolveFullBleedCanvasBitmap(config, safeW, safeH)
            val hasCustomElements = config.elementsJson.isNotBlank() && config.elementsJson.trim().startsWith("[")

            if (fullBleedBitmap != null) {
                // 1. 100% Full-Bleed Edge-to-Edge Canvas Rendering (zero letterboxing, zero forced UI overlays)
                drawFullBleedBitmap(layerCanvas, fullBleedBitmap, safeW, safeH)
                if (hasCustomElements) {
                    drawDeclarativeElements(layerCanvas, config.elementsJson, safeW.toFloat(), safeH.toFloat(), config)
                }
            } else if (hasCustomElements) {
                // 2. Declarative JSON Canvas Layers
                drawMinimalBackground(layerCanvas, contentRect, config)
                drawDeclarativeElements(layerCanvas, config.elementsJson, safeW.toFloat(), safeH.toFloat(), config)
            } else {
                // 3. Minimal Typography Card Fallback (clean, modern card with large readable text and generous whitespace)
                drawMinimalTypographyCard(layerCanvas, safeW.toFloat(), safeH.toFloat(), config, isCompact)
            }

            // Clip to smooth widget corners
            val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawRoundRect(contentRect, cornerRadius, cornerRadius, clipPaint)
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

        return output
    }

    /**
     * Draws the bitmap edge-to-edge covering 100% of the target widget dimensions with zero letterboxing.
     * If the bitmap aspect ratio is close to the widget aspect ratio (e.g. generated specifically for the widget),
     * it maps directly edge-to-edge; otherwise it uses center-crop (aspect-fill) so there are never empty bars.
     */
    private fun drawFullBleedBitmap(canvas: Canvas, src: Bitmap, dstW: Int, dstH: Int) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val srcW = src.width.toFloat().coerceAtLeast(1f)
        val srcH = src.height.toFloat().coerceAtLeast(1f)
        val targetW = dstW.toFloat()
        val targetH = dstH.toFloat()

        val srcRatio = srcW / srcH
        val dstRatio = targetW / targetH

        // If aspect ratios are within 20%, map directly edge-to-edge so no edges of a custom canvas are cropped;
        // otherwise center-crop (aspect-fill) to guarantee zero letterboxing.
        if (kotlin.math.abs(srcRatio - dstRatio) / dstRatio <= 0.20f) {
            val srcRect = Rect(0, 0, src.width, src.height)
            val dstRect = RectF(0f, 0f, targetW, targetH)
            canvas.drawBitmap(src, srcRect, dstRect, paint)
        } else {
            val scale = max(targetW / srcW, targetH / srcH)
            val scaledW = srcW * scale
            val scaledH = srcH * scale
            val left = (targetW - scaledW) / 2f
            val top = (targetH - scaledH) / 2f
            val dstRect = RectF(left, top, left + scaledW, top + scaledH)
            canvas.drawBitmap(src, Rect(0, 0, src.width, src.height), dstRect, paint)
        }
    }

    private fun resolveFullBleedCanvasBitmap(config: WidgetConfig, targetW: Int, targetH: Int): Bitmap? {
        val maxDim = max(targetW, targetH)
        if (config.canvasData.isNotBlank()) {
            decodeBitmapSafe(config.canvasData, maxDim)?.let { return it }
        }
        if (config.canvasPath.isNotBlank()) {
            decodeBitmapSafe(config.canvasPath, maxDim)?.let { return it }
        }
        if (config.imagePath.isNotBlank()) {
            decodeBitmapSafe(config.imagePath, maxDim)?.let { return it }
        }
        // Check automatic `<app_folder>/canvas.png` or `widget.png`
        if (config.targetApp.isNotBlank()) {
            val clean = config.targetApp.removePrefix("file://").substringBefore("?").substringBefore("#")
            val f = File(clean)
            val dir = if (f.isDirectory) f else f.parentFile
            if (dir != null && dir.exists()) {
                for (name in listOf("canvas.png", "widget.png", "widget_canvas.png")) {
                    val candidate = File(dir, name)
                    if (candidate.exists() && candidate.canRead()) {
                        decodeBitmapSafe(candidate.absolutePath, maxDim)?.let { return it }
                    }
                }
            }
        }
        return null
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
    private fun drawMinimalTypographyCard(
        canvas: Canvas,
        w: Float,
        h: Float,
        config: WidgetConfig,
        isCompact: Boolean
    ) {
        val rect = RectF(0f, 0f, w, h)
        drawMinimalBackground(canvas, rect, config)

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
            val safeTitle = TextUtils.ellipsize(config.title.uppercase(Locale.US), titlePaint, availW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(safeTitle, pad, pad + titlePaint.textSize, titlePaint)

            // Large readable primary text in center
            val mainPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = line1Color
                textSize = min(w, h) * 0.16f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val primaryText = config.line1.ifBlank { config.title }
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
            if (config.status.isNotBlank()) {
                val dotR = min(w, h) * 0.028f
                val bottomY = h - pad
                val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = statusColor }
                canvas.drawCircle(pad + dotR, bottomY - dotR * 1.2f, dotR, dotPaint)

                val stPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = statusColor
                    textSize = min(w, h) * 0.085f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                canvas.drawText(config.status, pad + dotR * 3.2f, bottomY, stPaint)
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
        if (config.status.isNotBlank()) {
            val statusPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = statusColor
                textSize = h * 0.072f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }
            val statusLabel = config.status.uppercase(Locale.US)
            val statusW = statusPaint.measureText(statusLabel)
            val dotR = h * 0.02f
            val rightX = w - padX
            canvas.drawText(statusLabel, rightX - statusW, headerY, statusPaint)

            val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = statusColor }
            val dotCy = headerY - (statusPaint.descent() + statusPaint.ascent()) / 2f
            canvas.drawCircle(rightX - statusW - dotR * 2.5f, dotCy, dotR, dotPaint)
            headerMaxW = (availW - statusW - dotR * 6f).coerceAtLeast(60f)
        }

        val safeTitle = TextUtils.ellipsize(config.title.uppercase(Locale.US), headerPaint, headerMaxW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(safeTitle, padX, headerY, headerPaint)

        // Center Hero Typography (Line 1)
        val primaryText = config.line1.ifBlank { config.title }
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
        if (config.line2.isNotBlank()) {
            val line2Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = line2Color
                textSize = h * 0.092f
            }
            drawMultilineText(
                canvas = canvas,
                text = config.line2,
                paint = line2Paint,
                x = padX,
                y = bodyTop + line1Height + h * 0.045f,
                maxWidth = availW.toInt(),
                maxLines = 2
            )
        }

        // Subtle footer caption (Line 3) at bottom-left if present
        if (config.line3.isNotBlank()) {
            val line3Paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = line3Color
                textSize = h * 0.068f
            }
            val safeLine3 = TextUtils.ellipsize(config.line3, line3Paint, availW, TextUtils.TruncateAt.END).toString()
            canvas.drawText(safeLine3, padX, h - padY * 0.75f, line3Paint)
        }
    }

    // =========================================================================
    // OPTIONAL DECLARATIVE JSON ELEMENTS PAINTER (`"elements"` / `"layers"`)
    // =========================================================================

    private fun drawDeclarativeElements(
        canvas: Canvas,
        elementsJson: String,
        canvasW: Float,
        canvasH: Float,
        config: WidgetConfig
    ) {
        try {
            val arr = JSONArray(elementsJson)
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
                            val rawVal = el.optDouble("progress", el.optDouble("value", 50.0)).toFloat()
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
                        val progress = el.optDouble("progress", el.optDouble("value", 50.0)).toFloat().coerceIn(0f, 100f)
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
                        val text = el.optString("text", el.optString("value", ""))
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
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, paint, maxWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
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
                var sample = 1
                while (bounds.outWidth / sample > maxDimPx * 2 || bounds.outHeight / sample > maxDimPx * 2) {
                    sample *= 2
                }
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
                var sample = 1
                while (bounds.outWidth / sample > maxDimPx * 2 || bounds.outHeight / sample > maxDimPx * 2) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                val decoded = BitmapFactory.decodeFile(file.absolutePath, opts)
                if (decoded != null) {
                    canvasBitmapCache.put(cacheKey, decoded)
                }
                decoded
            }
        } catch (e: Exception) {
            Log.w(TAG, "decodeBitmapSafe failed for $rawPathOrBase64", e)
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
