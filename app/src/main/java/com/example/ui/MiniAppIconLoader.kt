package com.example.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private object MiniAppIconCache {
    private const val MAX_CACHE_BYTES = 8 * 1024 * 1024 // 8 MB decoded icon LRU
    private const val MAX_ICON_PX = 160

    private val lru = object : LruCache<String, ImageBitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            return (value.width * value.height * 4).coerceAtLeast(1024)
        }
    }

    private fun buildCacheKey(iconPath: String): String {
        val f = File(iconPath)
        return if (f.exists()) "$iconPath|${f.lastModified()}|${f.length()}" else iconPath
    }

    fun getIfCached(iconPath: String): ImageBitmap? {
        return lru.get(buildCacheKey(iconPath))
    }

    fun decodeAndCache(iconPath: String): ImageBitmap? {
        val cacheKey = buildCacheKey(iconPath)
        lru.get(cacheKey)?.let { return it }
        return try {
            val file = File(iconPath)
            if (!file.exists() || !file.isFile || !file.canRead()) return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            val halfW = bounds.outWidth / 2
            val halfH = bounds.outHeight / 2
            while ((halfW / sampleSize) >= MAX_ICON_PX || (halfH / sampleSize) >= MAX_ICON_PX) {
                sampleSize *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize.coerceAtLeast(1)
            }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            val imageBitmap = bitmap.asImageBitmap()
            lru.put(cacheKey, imageBitmap)
            imageBitmap
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    fun evictAll() {
        lru.evictAll()
    }
}

private val SHORT_DATE_FORMATTER = object : ThreadLocal<SimpleDateFormat>() {
    override fun initialValue(): SimpleDateFormat = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault())
}

fun formatShortTimestamp(millis: Long): String {
    return SHORT_DATE_FORMATTER.get()!!.format(Date(millis))
}

fun invalidateMiniAppIconCache() {
    MiniAppIconCache.evictAll()
}

/**
 * Loads and downsamples a local MiniApp icon asynchronously on Dispatchers.IO with a bounded LRU cache.
 * Returns immediately from cache when available so scrolling lists never flicker or block the UI thread.
 */
@Composable
fun rememberMiniAppIcon(iconPath: String?): ImageBitmap? {
    if (iconPath.isNullOrBlank()) return null
    val initial = androidx.compose.runtime.remember(iconPath) { MiniAppIconCache.getIfCached(iconPath) }
    val icon by produceState(initialValue = initial, key1 = iconPath) {
        val cached = MiniAppIconCache.getIfCached(iconPath)
        value = cached ?: withContext(Dispatchers.IO) {
            MiniAppIconCache.decodeAndCache(iconPath)
        }
    }
    return icon
}
