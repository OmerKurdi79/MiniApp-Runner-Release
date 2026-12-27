package com.example.util

import android.app.WallpaperManager
import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import java.util.Locale

/**
 * Thin helper around [WallpaperManager] supporting `file://`, raw paths, relative paths,
 * and `content://` URIs for home, lock, or both screens.
 */
object WallpaperHelper {
    private const val TAG = "WallpaperHelper"

    internal fun resolveWallpaperFlags(target: String?): Int {
        return when (target?.trim()?.lowercase(Locale.ROOT).orEmpty()) {
            "home", "system" -> WallpaperManager.FLAG_SYSTEM
            "lock", "lockscreen" -> WallpaperManager.FLAG_LOCK
            else -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
        }
    }

    internal fun resolveWallpaperUri(rawPath: String?, appDir: File? = null): Uri? {
        val trimmed = rawPath?.trim().orEmpty()
        if (trimmed.isBlank()) return null

        if (trimmed.startsWith("content://", ignoreCase = true)) {
            return runCatching { Uri.parse(trimmed) }.getOrNull()
        }

        val localFile = when {
            trimmed.startsWith("file://", ignoreCase = true) -> {
                val decoded = Uri.decode(
                    trimmed.removePrefix("file://").substringBefore("?").substringBefore("#")
                )
                File(decoded)
            }
            trimmed.startsWith("/") -> File(trimmed)
            appDir != null -> File(appDir, trimmed)
            else -> File(trimmed)
        }

        val resolved = try {
            localFile.canonicalFile
        } catch (_: Exception) {
            localFile.absoluteFile
        }
        return if (resolved.exists() && resolved.isFile && resolved.canRead()) {
            Uri.fromFile(resolved)
        } else {
            null
        }
    }

    fun setWallpaper(
        context: Context,
        rawPath: String,
        target: String? = "both",
        appDir: File? = null
    ): Boolean {
        val uri = resolveWallpaperUri(rawPath, appDir) ?: run {
            Log.w(TAG, "Wallpaper source not found or unreadable: $rawPath")
            return false
        }
        val flags = resolveWallpaperFlags(target)
        val wm = WallpaperManager.getInstance(context) ?: return false
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                wm.setStream(stream, null, true, flags)
            } ?: run {
                Log.w(TAG, "Unable to open wallpaper stream for uri=$uri")
                return false
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed setting wallpaper from $uri (flags=$flags)", e)
            false
        }
    }
}
