package com.example.bridge

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.util.LruCache
import android.webkit.WebResourceResponse
import com.example.WebAppActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Headless installed-app metadata, cached icon streaming, and app-launch helper for local MiniApps.
 *
 * All calls are gated by [BridgePermissionGroup.APPS] (off by default, blocked on non-local origins).
 * Icons are served zero-copy over `https://miniapp.local/__appicon__?pkg=...&size=...&m=...`
 * with an in-memory [LruCache] + bounded disk cache under `cacheDir/miniapp_app_icons`.
 */
object NativeAppsBridge {
    private const val TAG = "NativeAppsBridge"

    const val ICON_PATH = "/__appicon__"
    private const val ICON_CACHE_DIR_NAME = "miniapp_app_icons"
    private const val MAX_MEMORY_CACHE_BYTES = 4 * 1024 * 1024 // 4 MB in-memory LRU
    private const val MAX_DISK_CACHE_BYTES = 24L * 1024L * 1024L // 24 MB on-disk LRU
    const val DEFAULT_ICON_SIZE = 128
    const val MIN_ICON_SIZE = 32
    const val MAX_ICON_SIZE = 256

    private val PACKAGE_NAME_REGEX = Regex("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")
    private val HEX_CHARS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    private val memoryCache = object : LruCache<String, ByteArray>(MAX_MEMORY_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
    private val inFlightLocks = ConcurrentHashMap<String, Any>()
    private val diskPruneRunning = AtomicBoolean(false)
    private val diskWriteCount = AtomicInteger(0)
    private val pruneExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MiniAppIconPruner").apply { isDaemon = true }
    }

    internal fun isValidPackageName(raw: String?): Boolean {
        val pkg = raw?.trim().orEmpty()
        return pkg.length in 3..255 && PACKAGE_NAME_REGEX.matches(pkg)
    }

    internal fun clampIconSize(sizePx: Int): Int = sizePx.coerceIn(MIN_ICON_SIZE, MAX_ICON_SIZE)

    fun buildIconUrl(
        packageName: String?,
        sizePx: Int = DEFAULT_ICON_SIZE,
        lastUpdateTime: Long = 0L
    ): String {
        val cleanPkg = packageName?.trim().orEmpty()
        if (!isValidPackageName(cleanPkg)) return ""
        val clampedSize = clampIconSize(sizePx)
        val builder = Uri.parse("${WebAppActivity.VIRTUAL_ORIGIN}$ICON_PATH").buildUpon()
            .appendQueryParameter("pkg", cleanPkg)
            .appendQueryParameter("size", clampedSize.toString())
        if (lastUpdateTime > 0L) {
            builder.appendQueryParameter("m", lastUpdateTime.toString())
        }
        return builder.build().toString()
    }

    fun getInstalledAppsJson(context: Context, optionsJson: String?): String {
        var includeSystem = true
        var includeDisabled = true
        var iconSize = DEFAULT_ICON_SIZE

        if (!optionsJson.isNullOrBlank()) {
            try {
                val opts = JSONObject(optionsJson)
                includeSystem = opts.optBoolean("includeSystem", true)
                includeDisabled = opts.optBoolean("includeDisabled", true)
                if (opts.has("iconSize")) {
                    iconSize = clampIconSize(opts.optInt("iconSize", DEFAULT_ICON_SIZE))
                }
            } catch (_: Exception) {
                // Keep defaults when optionsJson is empty or malformed
            }
        }

        val pm = context.applicationContext.packageManager
        val packages = getInstalledPackagesCompat(pm)
        val rows = ArrayList<Pair<String, JSONObject>>(packages.size)

        for (pkgInfo in packages) {
            val appInfo = pkgInfo.applicationInfo ?: continue
            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val enabled = appInfo.enabled
            if (!includeSystem && isSystem) continue
            if (!includeDisabled && !enabled) continue

            val pkgName = pkgInfo.packageName ?: continue
            if (!isValidPackageName(pkgName)) continue

            val label = try {
                pm.getApplicationLabel(appInfo)?.toString()?.trim()?.ifBlank { pkgName } ?: pkgName
            } catch (_: Exception) {
                pkgName
            }

            val apkSizeBytes = computeApkSizeBytes(appInfo)
            val lastUpdateTime = pkgInfo.lastUpdateTime.coerceAtLeast(0L)
            val versionName = pkgInfo.versionName.orEmpty()

            val obj = JSONObject().apply {
                put("packageName", pkgName)
                put("label", label)
                put("isSystem", isSystem)
                put("enabled", enabled)
                put("versionName", versionName)
                put("apkSizeBytes", apkSizeBytes)
                put("lastUpdateTime", lastUpdateTime)
                put("iconUrl", buildIconUrl(pkgName, iconSize, lastUpdateTime))
            }
            rows.add(label.lowercase(Locale.US) to obj)
        }

        rows.sortBy { it.first }
        val result = JSONArray()
        for ((_, item) in rows) {
            result.put(item)
        }
        return result.toString()
    }

    fun handleIconRequest(context: Context, uri: Uri): WebResourceResponse {
        val corsHeaders = mutableMapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
            "Access-Control-Allow-Headers" to "*"
        )

        val pkgName = uri.getQueryParameter("pkg").orEmpty().trim()
        if (!isValidPackageName(pkgName)) {
            corsHeaders["Cache-Control"] = "no-store"
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                404,
                "Not Found",
                corsHeaders,
                ByteArrayInputStream(ByteArray(0))
            )
        }

        val sizePx = clampIconSize(uri.getQueryParameter("size")?.toIntOrNull() ?: DEFAULT_ICON_SIZE)
        val stamp = uri.getQueryParameter("m").orEmpty().trim()

        val bytes = loadIconBytes(context.applicationContext, pkgName, sizePx, stamp)
        if (bytes == null || bytes.isEmpty()) {
            corsHeaders["Cache-Control"] = "no-store"
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                404,
                "Not Found",
                corsHeaders,
                ByteArrayInputStream(ByteArray(0))
            )
        }

        corsHeaders["Cache-Control"] = "public, max-age=31536000, immutable"
        corsHeaders["Content-Length"] = bytes.size.toString()
        return WebResourceResponse(
            "image/png",
            null,
            200,
            "OK",
            corsHeaders,
            ByteArrayInputStream(bytes)
        )
    }

    fun openApp(context: Context, packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (!isValidPackageName(pkg)) return false
        return try {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
            if (context !is Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed opening app $pkg", e)
            false
        }
    }

    fun openAppSettings(context: Context, packageName: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        if (!isValidPackageName(pkg)) return false
        return try {
            // Confirm package exists before launching Settings so callers get a clean false
            getPackageInfoCompat(context.packageManager, pkg)
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", pkg, null)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            context.startActivity(intent)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (e: Exception) {
            Log.w(TAG, "Failed opening app settings for $pkg", e)
            false
        }
    }

    private fun loadIconBytes(
        context: Context,
        packageName: String,
        sizePx: Int,
        stampHint: String
    ): ByteArray? {
        val pm = context.packageManager
        val pkgInfo = try {
            getPackageInfoCompat(pm, packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            return null
        } catch (e: Exception) {
            Log.w(TAG, "Failed resolving package info for $packageName", e)
            return null
        }
        val appInfo = pkgInfo.applicationInfo ?: return null
        val effectiveStamp = stampHint.ifBlank { pkgInfo.lastUpdateTime.coerceAtLeast(0L).toString() }
        val cacheKey = sha256Hex("$packageName|$sizePx|$effectiveStamp")

        // Tier 1: In-memory LRU
        memoryCache.get(cacheKey)?.let { return it }

        val lock = inFlightLocks.computeIfAbsent(cacheKey) { Any() }
        try {
            synchronized(lock) {
                memoryCache.get(cacheKey)?.let { return it }

                // Tier 2: Bounded disk cache
                val cacheDir = File(context.cacheDir, ICON_CACHE_DIR_NAME)
                val diskFile = File(cacheDir, "$cacheKey.png")
                if (diskFile.exists() && diskFile.isFile && diskFile.length() > 0L) {
                    try {
                        val cached = diskFile.readBytes()
                        if (cached.isNotEmpty()) {
                            memoryCache.put(cacheKey, cached)
                            return cached
                        }
                    } catch (_: Exception) {
                    }
                }

                // Tier 3: Render drawable safely to sizePx x sizePx ARGB_8888 PNG
                val drawable = try {
                    pm.getApplicationIcon(appInfo)
                } catch (_: PackageManager.NameNotFoundException) {
                    return null
                } catch (e: Exception) {
                    Log.w(TAG, "Failed loading icon drawable for $packageName", e)
                    return null
                }

                val pngBytes = renderDrawableToPng(drawable, sizePx) ?: return null
                memoryCache.put(cacheKey, pngBytes)
                writeDiskCache(cacheDir, diskFile, pngBytes)
                return pngBytes
            }
        } finally {
            inFlightLocks.remove(cacheKey, lock)
        }
    }

    private fun renderDrawableToPng(drawable: Drawable, sizePx: Int): ByteArray? {
        var bitmap: Bitmap? = null
        return try {
            bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val isAdaptive = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                drawable is AdaptiveIconDrawable
            val iw = drawable.intrinsicWidth
            val ih = drawable.intrinsicHeight
            if (isAdaptive || iw <= 0 || ih <= 0) {
                drawable.setBounds(0, 0, sizePx, sizePx)
            } else {
                val scale = minOf(sizePx.toFloat() / iw.toFloat(), sizePx.toFloat() / ih.toFloat())
                val drawW = (iw * scale).toInt().coerceIn(1, sizePx)
                val drawH = (ih * scale).toInt().coerceIn(1, sizePx)
                val left = (sizePx - drawW) / 2
                val top = (sizePx - drawH) / 2
                drawable.setBounds(left, top, left + drawW, top + drawH)
            }
            drawable.draw(canvas)

            val out = ByteArrayOutputStream(8 * 1024)
            if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                out.toByteArray()
            } else {
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed rendering icon bitmap", e)
            null
        } finally {
            try {
                if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
            } catch (_: Exception) {
            }
        }
    }

    private fun computeApkSizeBytes(appInfo: ApplicationInfo): Long {
        var total = 0L
        val base = appInfo.sourceDir
        if (!base.isNullOrBlank()) {
            total += safeFileLength(base)
        }
        val splits = appInfo.splitSourceDirs
        if (splits != null) {
            for (splitPath in splits) {
                if (!splitPath.isNullOrBlank()) {
                    total += safeFileLength(splitPath)
                }
            }
        }
        return total
    }

    private fun safeFileLength(path: String): Long {
        return try {
            val f = File(path)
            if (f.isFile) f.length().coerceAtLeast(0L) else 0L
        } catch (_: Exception) {
            0L
        }
    }

    @Suppress("DEPRECATION")
    private fun getInstalledPackagesCompat(pm: PackageManager): List<PackageInfo> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
        } else {
            pm.getInstalledPackages(0)
        }
    }

    @Suppress("DEPRECATION")
    private fun getPackageInfoCompat(pm: PackageManager, packageName: String): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            pm.getPackageInfo(packageName, 0)
        }
    }

    private fun writeDiskCache(cacheDir: File, target: File, bytes: ByteArray) {
        try {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val tmp = File(cacheDir, "${target.name}.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(target)) {
                target.writeBytes(bytes)
                tmp.delete()
            }
            if (diskWriteCount.incrementAndGet() % 32 == 0) {
                scheduleDiskPrune(cacheDir)
            }
        } catch (_: Exception) {
        }
    }

    private fun scheduleDiskPrune(cacheDir: File) {
        if (!diskPruneRunning.compareAndSet(false, true)) return
        pruneExecutor.execute {
            try {
                val files = cacheDir.listFiles { f -> f.isFile && f.name.endsWith(".png") } ?: return@execute
                var totalBytes = files.sumOf { it.length() }
                if (totalBytes <= MAX_DISK_CACHE_BYTES) return@execute
                val sorted = files.sortedBy { it.lastModified() }
                val targetBytes = (MAX_DISK_CACHE_BYTES * 0.75).toLong()
                for (f in sorted) {
                    if (totalBytes <= targetBytes) break
                    val len = f.length()
                    if (f.delete()) totalBytes -= len
                }
            } catch (_: Exception) {
            } finally {
                diskPruneRunning.set(false)
            }
        }
    }

    private fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }
}
