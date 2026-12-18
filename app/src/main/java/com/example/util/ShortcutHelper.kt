package com.example.util

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.example.WebAppActivity
import com.example.scanner.DirectoryScanner
import java.io.File
import java.util.Locale
import kotlin.math.abs

object ShortcutHelper {
    private const val TAG = "ShortcutHelper"
    private val TITLE_SPLIT_REGEX = Regex("[\\s_\\-]+")

    private val ICON_CANDIDATES = listOf(
        "icon.png",
        "icon.webp",
        "icon.jpg",
        "icon.jpeg",
        "logo.png",
        "apple-touch-icon.png",
        "favicon.png"
    )

    private val GRADIENT_PALETTES = listOf(
        Pair(Color.parseColor("#00D2B4"), Color.parseColor("#4F46E5")),
        Pair(Color.parseColor("#38BDF8"), Color.parseColor("#6366F1")),
        Pair(Color.parseColor("#10B981"), Color.parseColor("#0D9488")),
        Pair(Color.parseColor("#F59E0B"), Color.parseColor("#EF4444")),
        Pair(Color.parseColor("#EC4899"), Color.parseColor("#8B5CF6")),
        Pair(Color.parseColor("#06B6D4"), Color.parseColor("#3B82F6"))
    )

    /**
     * Finds `<app_folder>/icon.png` (or similar icon file) for a given HTML file or folder.
     */
    fun findDefaultIconFile(appFileOrUrl: String): File? {
        val cleanPath = appFileOrUrl.trim().removePrefix("file://").substringBefore("?").substringBefore("#")
        if (cleanPath.isBlank()) return null

        val target = File(cleanPath)
        val folder = if (target.isDirectory) target else target.parentFile ?: return null
        if (!folder.exists() || !folder.isDirectory) return null

        // 1. Check standard <app_folder>/icon.png, logo.png, etc.
        for (candidate in ICON_CANDIDATES) {
            val iconFile = File(folder, candidate)
            if (iconFile.exists() && iconFile.isFile && iconFile.canRead()) {
                return iconFile
            }
        }

        // 2. If single HTML file (e.g. calculator.html), check calculator.png
        if (target.isFile) {
            val baseName = target.nameWithoutExtension
            for (ext in listOf("png", "webp", "jpg")) {
                val sibling = File(folder, "$baseName.$ext")
                if (sibling.exists() && sibling.isFile && sibling.canRead()) {
                    return sibling
                }
            }
        }

        return null
    }

    /**
     * Appends a URL query parameter (e.g. `?sharedText=...`) cleanly to a `file://` or `http(s)://` URL.
     */
    fun appendQueryParam(url: String, key: String, value: String): String {
        if (url.isBlank() || value.isEmpty()) return url
        val encodedKey = Uri.encode(key)
        val encodedVal = Uri.encode(value)
        val hashIndex = url.indexOf('#')
        val basePart = if (hashIndex >= 0) url.substring(0, hashIndex) else url
        val fragmentPart = if (hashIndex >= 0) url.substring(hashIndex) else ""
        val separator = if (basePart.contains('?')) "&" else "?"
        return "$basePart$separator$encodedKey=$encodedVal$fragmentPart"
    }

    /**
     * Resolves an appPath (folder name, relative path, absolute path, or file:// URL) to a launchable URL.
     */
    fun resolveLaunchUrl(context: Context, rawAppPath: String, currentAppUrl: String? = null): String {
        val trimmed = rawAppPath.trim()
        if (trimmed.isEmpty()) {
            return currentAppUrl ?: ""
        }
        if (trimmed.startsWith("file://") || trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            if (trimmed.startsWith("file://")) {
                val pathWithoutQuery = Uri.decode(trimmed.removePrefix("file://").substringBefore("?").substringBefore("#"))
                val queryAndHash = trimmed.substringAfter(trimmed.substringBefore("?").substringBefore("#"), "")
                val rawFile = File(pathWithoutQuery)
                val canonicalTarget = try {
                    if (rawFile.isDirectory) File(rawFile, "index.html").canonicalFile else rawFile.canonicalFile
                } catch (_: Exception) {
                    if (rawFile.isDirectory) File(rawFile, "index.html").absoluteFile else rawFile.absoluteFile
                }
                return "file://${canonicalTarget.absolutePath}$queryAndHash"
            }
            return trimmed
        }

        val prefs = context.getSharedPreferences("miniapp_runner_prefs", Context.MODE_PRIVATE)
        val rootDirPath = prefs.getString("selected_dir", DirectoryScanner.DEFAULT_DIR.absolutePath)
            ?: DirectoryScanner.DEFAULT_DIR.absolutePath

        val pathPart = trimmed.substringBefore("?").substringBefore("#")
        val queryAndHash = trimmed.removePrefix(pathPart)

        val candidateFile = when {
            pathPart.startsWith("/") -> File(pathPart)
            !currentAppUrl.isNullOrBlank() && currentAppUrl.startsWith("file://") -> {
                val currentClean = currentAppUrl.removePrefix("file://").substringBefore("?").substringBefore("#")
                val currentDir = File(currentClean).parentFile
                val relToCurrent = if (currentDir != null) File(currentDir, pathPart) else null
                if (relToCurrent != null && relToCurrent.exists()) relToCurrent else File(rootDirPath, pathPart)
            }
            else -> File(rootDirPath, pathPart)
        }

        if (candidateFile.isDirectory) {
            val indexFile = File(candidateFile, "index.html")
            if (indexFile.exists()) {
                return "file://${indexFile.absolutePath}$queryAndHash"
            }
            val firstHtml = candidateFile.listFiles { _, name ->
                name.endsWith(".html", ignoreCase = true)
            }?.firstOrNull()
            if (firstHtml != null) {
                return "file://${firstHtml.absolutePath}$queryAndHash"
            }
            return "file://${indexFile.absolutePath}$queryAndHash"
        }

        return "file://${candidateFile.absolutePath}$queryAndHash"
    }

    /**
     * Loads a custom icon Bitmap from iconPath (or auto-detects <app_folder>/icon.png).
     */
    fun loadCustomIconBitmap(
        rawIconPath: String?,
        resolvedAppUrl: String
    ): Bitmap? {
        val trimmedIcon = rawIconPath?.trim().orEmpty()

        try {
            // 1. Base64 data URI support (downsampled to avoid OOM on high-res icons)
            if (trimmedIcon.startsWith("data:image")) {
                val base64Data = trimmedIcon.substringAfter("base64,", "")
                if (base64Data.isNotEmpty()) {
                    val bytes = Base64.decode(base64Data, Base64.DEFAULT)
                    val decoded = decodeSampledByteArray(bytes, 256)
                    if (decoded != null) {
                        return try {
                            formatShortcutBitmap(decoded)
                        } finally {
                            decoded.recycle()
                        }
                    }
                }
            }

            // 2. Explicit icon file path (absolute or relative to app folder)
            if (trimmedIcon.isNotEmpty()) {
                val cleanIconPath = trimmedIcon.removePrefix("file://").substringBefore("?")
                val iconFile = if (cleanIconPath.startsWith("/")) {
                    File(cleanIconPath)
                } else {
                    val cleanAppUrl = resolvedAppUrl.removePrefix("file://").substringBefore("?").substringBefore("#")
                    val appFolder = File(cleanAppUrl).let {
                        if (it.isDirectory) it else it.parentFile
                    }
                    if (appFolder != null) File(appFolder, cleanIconPath) else File(cleanIconPath)
                }

                if (iconFile.exists() && iconFile.isFile && iconFile.canRead()) {
                    val decoded = decodeSampledBitmap(iconFile, 256)
                    if (decoded != null) {
                        return try {
                            formatShortcutBitmap(decoded)
                        } finally {
                            decoded.recycle()
                        }
                    }
                }
            }

            // 3. Auto-detect <app_folder>/icon.png
            val autoIconFile = findDefaultIconFile(resolvedAppUrl)
            if (autoIconFile != null) {
                val decoded = decodeSampledBitmap(autoIconFile, 256)
                if (decoded != null) {
                    return try {
                        formatShortcutBitmap(decoded)
                    } finally {
                        decoded.recycle()
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error loading custom shortcut icon bitmap", e)
        }

        return null
    }

    private fun decodeSampledByteArray(bytes: ByteArray, reqSize: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        var inSampleSize = 1
        while (options.outWidth / inSampleSize > reqSize * 2 ||
            options.outHeight / inSampleSize > reqSize * 2
        ) {
            inSampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    private fun decodeSampledBitmap(file: File, reqSize: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        var inSampleSize = 1
        while (options.outWidth / inSampleSize > reqSize * 2 ||
            options.outHeight / inSampleSize > reqSize * 2
        ) {
            inSampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { this.inSampleSize = inSampleSize }
        return BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
    }

    /**
     * Center-crops and rounds a loaded bitmap to a clean 192x192 launcher shortcut icon.
     */
    private fun formatShortcutBitmap(src: Bitmap): Bitmap {
        val size = 192
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        val minEdge = minOf(src.width, src.height)
        val srcX = (src.width - minEdge) / 2
        val srcY = (src.height - minEdge) / 2
        val srcRect = Rect(srcX, srcY, srcX + minEdge, srcY + minEdge)
        val dstRect = Rect(0, 0, size, size)
        val dstRectF = RectF(dstRect)

        val radius = size * 0.22f
        canvas.drawRoundRect(dstRectF, radius, radius, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(src, srcRect, dstRect, paint)
        return output
    }

    /**
     * Generates a unique custom monogram icon bitmap when a MiniApp doesn't have an icon.png yet.
     */
    fun generateUniqueFallbackIconBitmap(title: String, seedPath: String): Bitmap {
        val size = 192
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        val paletteIndex = abs((title + seedPath).hashCode()) % GRADIENT_PALETTES.size
        val (startColor, endColor) = GRADIENT_PALETTES[paletteIndex]

        paint.shader = LinearGradient(
            0f,
            0f,
            size.toFloat(),
            size.toFloat(),
            startColor,
            endColor,
            Shader.TileMode.CLAMP
        )

        val radius = size * 0.24f
        canvas.drawRoundRect(RectF(0f, 0f, size.toFloat(), size.toFloat()), radius, radius, paint)

        // Subtle inner border
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = Color.argb(65, 255, 255, 255)
        }
        canvas.drawRoundRect(RectF(2f, 2f, size - 2f, size - 2f), radius, radius, borderPaint)

        // Extract 1-2 initials from title
        val words = title.trim().split(TITLE_SPLIT_REGEX).filter { it.isNotEmpty() }
        val initials = when {
            words.size >= 2 -> "${words[0].first()}${words[1].first()}".uppercase(Locale.US)
            words.size == 1 && words[0].length >= 2 -> words[0].take(2).uppercase(Locale.US)
            words.size == 1 -> words[0].take(1).uppercase(Locale.US)
            else -> "MA"
        }

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 76f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val textBounds = Rect()
        textPaint.getTextBounds(initials, 0, initials.length, textBounds)
        val textY = size / 2f - textBounds.exactCenterY()
        canvas.drawText(initials, size / 2f, textY, textPaint)

        return output
    }

    /**
     * Pins a standalone shortcut to the Android Home Screen for the given MiniApp,
     * supporting custom shortcut names and custom per-app icon bitmaps.
     */
    fun pinShortcut(
        context: Context,
        name: String,
        appPath: String,
        iconPath: String? = null,
        currentAppUrl: String? = null,
        useAdaptiveBitmap: Boolean = false
    ): Boolean {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            return false
        }

        val resolvedUrl = resolveLaunchUrl(context, appPath, currentAppUrl)
        if (resolvedUrl.isBlank()) return false

        val cleanName = name.trim().ifBlank { "MiniApp" }
        val customBitmap = loadCustomIconBitmap(iconPath, resolvedUrl)
            ?: generateUniqueFallbackIconBitmap(cleanName, resolvedUrl)

        val iconCompat = if (useAdaptiveBitmap) {
            IconCompat.createWithAdaptiveBitmap(customBitmap)
        } else {
            IconCompat.createWithBitmap(customBitmap)
        }

        val launchIntent = WebAppActivity.createLaunchIntent(
            context = context,
            path = resolvedUrl,
            title = cleanName
        )

        // Also update any previously pinned shortcut using the base URL ID
        try {
            val baseShortcutId = "miniapp_shortcut_${abs(resolvedUrl.hashCode())}"
            val baseShortcut = ShortcutInfoCompat.Builder(context, baseShortcutId)
                .setShortLabel(cleanName.take(24))
                .setLongLabel(cleanName)
                .setIcon(iconCompat)
                .setIntent(launchIntent)
                .build()
            ShortcutManagerCompat.updateShortcuts(context, listOf(baseShortcut))
        } catch (e: Exception) {
            Log.w(TAG, "updateShortcuts base ID warning", e)
        }

        val shortcutId = "miniapp_shortcut_${abs((resolvedUrl + "_" + cleanName).hashCode())}"
        val shortcutInfo = ShortcutInfoCompat.Builder(context, shortcutId)
            .setShortLabel(cleanName.take(24))
            .setLongLabel(cleanName)
            .setIcon(iconCompat)
            .setIntent(launchIntent)
            .build()

        return try {
            ShortcutManagerCompat.updateShortcuts(context, listOf(shortcutInfo))
            ShortcutManagerCompat.requestPinShortcut(context, shortcutInfo, null)
        } catch (e: Exception) {
            Log.e(TAG, "requestPinShortcut failed", e)
            false
        }
    }
}
