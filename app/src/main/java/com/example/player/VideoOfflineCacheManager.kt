package com.example.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Persistent Media3 SimpleCache + targeted range pre-buffer engine.
 *
 * Uses [NoOpCacheEvictor] so buffered video ranges are NEVER auto-evicted until the user
 * explicitly deletes them. Supports buffering an exact minute/MB window starting from any
 * timestamp (e.g., minute 30 -> minute 35 or minute 50) directly to disk with ~64 KB RAM,
 * plus container header/tail caching so offline playback works with Wi-Fi completely OFF.
 */
@OptIn(UnstableApi::class)
object VideoOfflineCacheManager {
    private const val TAG = "VideoOfflineCache"
    private const val HEADER_TAIL_BYTES = 2L * 1024L * 1024L // 2 MB for MP4 moov / MKV Cues
    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val lock = Any()
    @Volatile private var cacheInstance: SimpleCache? = null

    private val probeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val mediaHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(75, TimeUnit.SECONDS)
            .build()
    }

    fun getCacheRootDir(context: Context): File {
        val base = context.applicationContext.getExternalFilesDir(null)
            ?: context.applicationContext.filesDir
        return File(base, "video_offline_cache").apply { mkdirs() }
    }

    private fun getMetaDir(context: Context): File {
        return File(getCacheRootDir(context), "_meta").apply { mkdirs() }
    }

    private fun getDataDir(context: Context): File {
        return File(getCacheRootDir(context), "spans").apply { mkdirs() }
    }

    fun getCache(context: Context): SimpleCache {
        cacheInstance?.let { return it }
        synchronized(lock) {
            cacheInstance?.let { return it }
            val appCtx = context.applicationContext
            val dbProvider = StandaloneDatabaseProvider(appCtx)
            val created = SimpleCache(getDataDir(appCtx), NoOpCacheEvictor(), dbProvider)
            cacheInstance = created
            return created
        }
    }

    fun resolveCacheKey(explicitKey: String?, url: String): String {
        val cleanExplicit = explicitKey?.trim().orEmpty()
        if (cleanExplicit.isNotEmpty()) {
            return cleanExplicit.replace(Regex("[^A-Za-z0-9._:-]"), "_").take(120)
        }
        val trimmedUrl = url.trim()
        // For TorrServer /stream URLs, key by torrent link/hash + file index so port/filename changes share cache
        if (trimmedUrl.contains("/stream", ignoreCase = true) && trimmedUrl.contains("link=")) {
            val uri = runCatching { Uri.parse(trimmedUrl) }.getOrNull()
            val link = uri?.getQueryParameter("link").orEmpty()
            val idx = uri?.getQueryParameter("index") ?: "1"
            if (link.isNotBlank()) {
                return "torr_${sha256Short("$link#$idx")}"
            }
        }
        return "vid_${sha256Short(trimmedUrl)}"
    }

    fun isNetworkConnected(context: Context): Boolean {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    fun getCachedBytes(context: Context, cacheKey: String): Long {
        if (cacheKey.isBlank()) return 0L
        return try {
            val cache = getCache(context)
            cache.getCachedSpans(cacheKey).sumOf { it.length }
        } catch (_: Exception) {
            0L
        }
    }

    fun hasCachedData(context: Context, cacheKey: String): Boolean {
        return getCachedBytes(context, cacheKey) > 0L
    }

    fun getKnownContentLength(context: Context, cacheKey: String): Long {
        if (cacheKey.isBlank()) return C.LENGTH_UNSET.toLong()
        val fromCache = try {
            ContentMetadata.getContentLength(getCache(context).getContentMetadata(cacheKey))
        } catch (_: Exception) {
            C.LENGTH_UNSET.toLong()
        }
        if (fromCache > 0L) return fromCache
        val meta = readMeta(context, cacheKey)
        val fromMeta = meta?.optLong("totalBytes", -1L) ?: -1L
        return if (fromMeta > 0L) fromMeta else C.LENGTH_UNSET.toLong()
    }

    fun createDataSourceFactory(
        context: Context,
        headers: Map<String, String>,
        cacheEnabled: Boolean,
        offlineOnly: Boolean
    ): DataSource.Factory {
        val httpFactory = OkHttpDataSource.Factory(mediaHttpClient).apply {
            val ua = headers.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value
                ?: DEFAULT_USER_AGENT
            setUserAgent(ua)
            if (headers.isNotEmpty()) {
                setDefaultRequestProperties(headers)
            }
        }
        val upstream = DefaultDataSource.Factory(context.applicationContext, httpFactory)
        if (!cacheEnabled && !offlineOnly) {
            return upstream
        }

        val cache = getCache(context)
        return if (offlineOnly) {
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(null)
                .setCacheWriteDataSinkFactory(null)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        } else {
            val sinkFactory = CacheDataSink.Factory()
                .setCache(cache)
                .setFragmentSize(2L * 1024L * 1024L)
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setCacheWriteDataSinkFactory(sinkFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        }
    }

    data class CachedVideoEntry(
        val cacheKey: String,
        val title: String,
        val url: String,
        val cachedBytes: Long,
        val totalBytes: Long,
        val durationMs: Long,
        val cachedDurationMs: Long,
        val ownerStorageId: String,
        val ownerTitle: String,
        val updatedAtMs: Long
    )

    fun touchManifest(
        context: Context,
        cacheKey: String,
        url: String,
        title: String? = null,
        durationMs: Long = 0L,
        totalBytes: Long = 0L,
        newRangeStartMs: Long? = null,
        newRangeEndMs: Long? = null,
        ownerStorageId: String? = null,
        ownerTitle: String? = null
    ) {
        if (cacheKey.isBlank()) return
        synchronized(lock) {
            val existing = readMeta(context, cacheKey) ?: JSONObject()
            existing.put("cacheKey", cacheKey)
            if (url.isNotBlank()) existing.put("url", url)
            if (!title.isNullOrBlank()) existing.put("title", title)
            if (!ownerStorageId.isNullOrBlank()) existing.put("ownerStorageId", ownerStorageId)
            if (!ownerTitle.isNullOrBlank()) existing.put("ownerTitle", ownerTitle)
            if (durationMs > 0L) existing.put("durationMs", durationMs)
            val resolvedTotal = when {
                totalBytes > 0L -> totalBytes
                existing.optLong("totalBytes", 0L) > 0L -> existing.optLong("totalBytes", 0L)
                else -> getKnownContentLength(context, cacheKey).takeIf { it > 0L } ?: 0L
            }
            if (resolvedTotal > 0L) existing.put("totalBytes", resolvedTotal)
            existing.put("updatedAtMs", System.currentTimeMillis())

            if (newRangeStartMs != null && newRangeEndMs != null && newRangeEndMs > newRangeStartMs) {
                val merged = mergeRanges(existing.optJSONArray("ranges"), newRangeStartMs, newRangeEndMs)
                existing.put("ranges", merged)
            } else if (!existing.has("ranges")) {
                existing.put("ranges", JSONArray())
            }

            writeMeta(context, cacheKey, existing)
        }
    }

    data class PrebufferRequest(
        val url: String,
        val cacheKey: String,
        val headers: Map<String, String>,
        val startMs: Long,
        val durationMsToBuffer: Long,
        val sizeMb: Double,
        val totalDurationMs: Long,
        val totalBytesHint: Long,
        val title: String,
        val ownerStorageId: String = "",
        val ownerTitle: String = ""
    )

    fun prebufferRange(
        context: Context,
        req: PrebufferRequest,
        cancelFlag: AtomicBoolean,
        onProgress: (JSONObject) -> Unit
    ): JSONObject {
        val cleanUrl = req.url.trim()
        if (cleanUrl.isEmpty()) {
            return JSONObject().apply {
                put("ok", false)
                put("error", "Missing video URL for pre-buffering")
            }
        }

        val cache = getCache(context)
        val uri = normalizeUri(cleanUrl)
        val httpFactory = OkHttpDataSource.Factory(probeClient).apply {
            val ua = req.headers.entries
                .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
                ?.value
                ?: DEFAULT_USER_AGENT
            setUserAgent(ua)
            if (req.headers.isNotEmpty()) {
                setDefaultRequestProperties(req.headers)
            }
        }
        val upstream = DefaultDataSource.Factory(context.applicationContext, httpFactory)
        val cacheDataSource = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstream)
            .setCacheWriteDataSinkFactory(
                CacheDataSink.Factory()
                    .setCache(cache)
                    .setFragmentSize(2L * 1024L * 1024L)
            )
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()

        return try {
            // 1. Resolve total file byte length (needed for exact minute->byte mapping & tail index)
            var totalBytes = req.totalBytesHint
            if (totalBytes <= 0L) {
                totalBytes = getKnownContentLength(context, req.cacheKey)
            }
            if (totalBytes <= 0L && (cleanUrl.startsWith("http://", true) || cleanUrl.startsWith("https://", true))) {
                totalBytes = probeContentLength(cleanUrl, req.headers)
            }

            val totalDurationMs = req.totalDurationMs.coerceAtLeast(0L)
            val targetDurationMs = req.durationMsToBuffer.coerceAtLeast(0L)

            // 2. Determine exact byte range to cache
            val startByte: Long
            val lengthBytes: Long
            val estimatedEndMs: Long

            if (totalBytes > 0L && totalDurationMs > 0L && targetDurationMs > 0L) {
                val bytesPerMs = totalBytes.toDouble() / totalDurationMs.toDouble()
                val paddedStartMs = (req.startMs - 4_000L).coerceAtLeast(0L)
                startByte = (paddedStartMs * bytesPerMs).toLong().coerceIn(0L, totalBytes)
                // Add 12% VBR headroom so high-bitrate scenes never fall short of requested minutes
                val rawLen = (targetDurationMs * bytesPerMs * 1.12).toLong().coerceAtLeast(2L * 1024L * 1024L)
                lengthBytes = rawLen.coerceAtMost((totalBytes - startByte).coerceAtLeast(0L))
                estimatedEndMs = (req.startMs + targetDurationMs).coerceAtMost(totalDurationMs)
            } else if (req.sizeMb > 0.0) {
                val desiredBytes = (req.sizeMb * 1024.0 * 1024.0).toLong().coerceAtLeast(1024L * 1024L)
                startByte = if (totalBytes > 0L && totalDurationMs > 0L && req.startMs > 0L) {
                    val bytesPerMs = totalBytes.toDouble() / totalDurationMs.toDouble()
                    ((req.startMs - 4_000L).coerceAtLeast(0L) * bytesPerMs).toLong().coerceIn(0L, totalBytes)
                } else {
                    0L
                }
                lengthBytes = if (totalBytes > 0L) {
                    desiredBytes.coerceAtMost((totalBytes - startByte).coerceAtLeast(0L))
                } else {
                    desiredBytes
                }
                estimatedEndMs = if (totalBytes > 0L && totalDurationMs > 0L) {
                    val msAdded = ((lengthBytes.toDouble() / totalBytes.toDouble()) * totalDurationMs.toDouble()).toLong()
                    (req.startMs + msAdded).coerceAtMost(totalDurationMs)
                } else {
                    req.startMs + targetDurationMs
                }
            } else {
                // Fallback default: 60 MB from startByte
                val fallbackBytes = 60L * 1024L * 1024L
                startByte = 0L
                lengthBytes = if (totalBytes > 0L) fallbackBytes.coerceAtMost(totalBytes) else fallbackBytes
                estimatedEndMs = req.startMs + targetDurationMs
            }

            if (lengthBytes <= 0L) {
                return JSONObject().apply {
                    put("ok", true)
                    put("cacheKey", req.cacheKey)
                    put("done", true)
                    put("progress", 100)
                    put("cachedBytes", getCachedBytes(context, req.cacheKey))
                    put("targetBytes", 0L)
                }
            }

            val ioBuf = ByteArray(64 * 1024)
            var lastEmitMs = 0L

            // 3. Cache container header (first 2 MB) & tail index (last 2 MB) so offline MKV/MP4 seeking works immediately.
            // Skip tail fetch for localhost/127.0.0.1 (TorrServer) so it isn't forced to seek to EOF and starve live playback.
            val host = uri.host?.lowercase(Locale.US).orEmpty()
            val isLocalhost = host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]"
            if (totalBytes > 0L) {
                val headLen = minOf(HEADER_TAIL_BYTES, totalBytes)
                if (!cancelFlag.get()) {
                    runCacheWriterSegment(cacheDataSource, uri, req.cacheKey, 0L, headLen, ioBuf, cancelFlag, null)
                }
                if (!isLocalhost && !cancelFlag.get() && totalBytes > HEADER_TAIL_BYTES * 2L) {
                    val tailStart = (totalBytes - HEADER_TAIL_BYTES).coerceAtLeast(0L)
                    runCacheWriterSegment(cacheDataSource, uri, req.cacheKey, tailStart, HEADER_TAIL_BYTES, ioBuf, cancelFlag, null)
                }
            }

            // 4. Cache the exact target range (e.g., Minute 30 -> Minute 35 or Minute 50) and STOP cleanly!
            var lastBytesCachedInWindow = 0L
            if (!cancelFlag.get()) {
                runCacheWriterSegment(
                    cacheDataSource = cacheDataSource,
                    uri = uri,
                    cacheKey = req.cacheKey,
                    position = startByte,
                    length = lengthBytes,
                    ioBuf = ioBuf,
                    cancelFlag = cancelFlag
                ) { requestLength, bytesCached ->
                    lastBytesCachedInWindow = bytesCached
                    val now = System.currentTimeMillis()
                    if (now - lastEmitMs >= 250L || bytesCached >= requestLength) {
                        lastEmitMs = now
                        val denom = requestLength.coerceAtLeast(1L).toDouble()
                        val pct = ((bytesCached.toDouble() / denom) * 100.0).toInt().coerceIn(0, 100)
                        val targetMins = targetDurationMs.toDouble() / 60_000.0
                        val cachedMins = targetMins * (bytesCached.toDouble() / denom)
                        onProgress(
                            JSONObject().apply {
                                put("cacheKey", req.cacheKey)
                                put("progress", pct)
                                put("cachedBytes", bytesCached)
                                put("targetBytes", requestLength)
                                put("totalCachedBytes", getCachedBytes(context, req.cacheKey))
                                put("startMs", req.startMs)
                                put("endMs", estimatedEndMs)
                                put("cachedMinutes", Math.round(cachedMins * 10.0) / 10.0)
                                put("targetMinutes", Math.round(targetMins * 10.0) / 10.0)
                                put("done", false)
                                put("cancelled", false)
                            }
                        )
                    }
                }
            }

            val wasCancelled = cancelFlag.get()
            val actualRatio = (lastBytesCachedInWindow.toDouble() / lengthBytes.coerceAtLeast(1L).toDouble())
                .coerceIn(0.0, 1.0)
            val achievedEndMs = if (estimatedEndMs > req.startMs) {
                req.startMs + ((estimatedEndMs - req.startMs) * actualRatio).toLong()
            } else {
                estimatedEndMs
            }

            touchManifest(
                context = context,
                cacheKey = req.cacheKey,
                url = cleanUrl,
                title = req.title,
                durationMs = totalDurationMs,
                totalBytes = totalBytes,
                newRangeStartMs = if (achievedEndMs > req.startMs) req.startMs else null,
                newRangeEndMs = if (achievedEndMs > req.startMs) achievedEndMs else null,
                ownerStorageId = req.ownerStorageId,
                ownerTitle = req.ownerTitle
            )

            val totalCachedNow = getCachedBytes(context, req.cacheKey)
            val finalObj = JSONObject().apply {
                put("ok", !wasCancelled)
                put("cacheKey", req.cacheKey)
                put("done", !wasCancelled)
                put("cancelled", wasCancelled)
                put("progress", if (wasCancelled) (actualRatio * 100.0).toInt() else 100)
                put("cachedBytes", lastBytesCachedInWindow)
                put("targetBytes", lengthBytes)
                put("totalCachedBytes", totalCachedNow)
                put("totalCachedMb", Math.round((totalCachedNow / (1024.0 * 1024.0)) * 10.0) / 10.0)
                put("startMs", req.startMs)
                put("endMs", achievedEndMs)
                put("canPlayOffline", totalCachedNow > 0L)
            }
            onProgress(finalObj)
            finalObj
        } catch (e: Exception) {
            val isCancel = cancelFlag.get() || e is InterruptedException
            Log.w(TAG, "prebufferRange ended (cancelled=$isCancel): ${e.message}")
            val errObj = JSONObject().apply {
                put("ok", false)
                put("cacheKey", req.cacheKey)
                put("done", false)
                put("cancelled", isCancel)
                put("totalCachedBytes", getCachedBytes(context, req.cacheKey))
                if (!isCancel) {
                    put("error", e.localizedMessage ?: "Pre-buffer failed")
                }
            }
            onProgress(errObj)
            errObj
        }
    }

    private fun runCacheWriterSegment(
        cacheDataSource: CacheDataSource,
        uri: Uri,
        cacheKey: String,
        position: Long,
        length: Long,
        ioBuf: ByteArray,
        cancelFlag: AtomicBoolean,
        onSegmentProgress: ((requestLength: Long, bytesCached: Long) -> Unit)?
    ) {
        if (length <= 0L || cancelFlag.get()) return
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setKey(cacheKey)
            .setPosition(position)
            .setLength(length)
            .build()

        var writerRef: CacheWriter? = null
        val listener = CacheWriter.ProgressListener { requestLength, bytesCached, _ ->
            if (cancelFlag.get()) {
                writerRef?.cancel()
                return@ProgressListener
            }
            onSegmentProgress?.invoke(requestLength, bytesCached)
        }
        val writer = CacheWriter(cacheDataSource, spec, ioBuf, listener)
        writerRef = writer
        writer.cache()
    }

    fun getCacheInfoJson(context: Context, cacheKey: String): String {
        val cleanKey = cacheKey.trim()
        if (cleanKey.isEmpty()) {
            return JSONObject().apply {
                put("ok", false)
                put("canPlayOffline", false)
                put("cachedBytes", 0L)
            }.toString()
        }
        val cachedBytes = getCachedBytes(context, cleanKey)
        val totalBytes = getKnownContentLength(context, cleanKey).takeIf { it > 0L } ?: 0L
        val meta = readMeta(context, cleanKey)
        return JSONObject().apply {
            put("ok", true)
            put("cacheKey", cleanKey)
            put("canPlayOffline", cachedBytes > 0L)
            put("cachedBytes", cachedBytes)
            put("cachedMb", Math.round((cachedBytes / (1024.0 * 1024.0)) * 10.0) / 10.0)
            put("totalBytes", totalBytes)
            put("url", meta?.optString("url", "").orEmpty())
            put("title", meta?.optString("title", "").orEmpty())
            put("ownerStorageId", meta?.optString("ownerStorageId", "").orEmpty())
            put("ownerTitle", meta?.optString("ownerTitle", "").orEmpty())
            put("durationMs", meta?.optLong("durationMs", 0L) ?: 0L)
            put("updatedAtMs", meta?.optLong("updatedAtMs", 0L) ?: 0L)
            put("ranges", meta?.optJSONArray("ranges") ?: JSONArray())
        }.toString()
    }

    fun getTotalCacheBytes(context: Context): Long {
        return try {
            val root = getCacheRootDir(context)
            if (!root.exists()) return 0L
            var total = 0L
            root.walkTopDown().forEach { f ->
                if (f.isFile) total += f.length()
            }
            total
        } catch (_: Exception) {
            0L
        }
    }

    fun listCachedVideoEntries(context: Context): List<CachedVideoEntry> {
        val allKeys = LinkedHashSet<String>()
        runCatching {
            val cache = getCache(context)
            allKeys.addAll(cache.keys)
        }
        getMetaDir(context).listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".json")) {
                val obj = runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrNull()
                val key = obj?.optString("cacheKey", "").orEmpty()
                if (key.isNotBlank()) allKeys.add(key)
            }
        }

        val out = mutableListOf<CachedVideoEntry>()
        for (key in allKeys) {
            val cachedBytes = getCachedBytes(context, key)
            if (cachedBytes <= 0L) continue
            val meta = readMeta(context, key)
            val totalBytes = getKnownContentLength(context, key).takeIf { it > 0L } ?: 0L
            val ranges = meta?.optJSONArray("ranges")
            var cachedDurationMs = 0L
            if (ranges != null) {
                for (i in 0 until ranges.length()) {
                    val r = ranges.optJSONObject(i) ?: continue
                    val s = r.optLong("startMs", 0L)
                    val e = r.optLong("endMs", 0L)
                    if (e > s) cachedDurationMs += (e - s)
                }
            }
            val rawUrl = meta?.optString("url", "").orEmpty()
            val fallbackTitle = rawUrl.substringAfterLast("/").substringBefore("?").ifBlank { key }
            out.add(
                CachedVideoEntry(
                    cacheKey = key,
                    title = meta?.optString("title", "").orEmpty().ifBlank { fallbackTitle },
                    url = rawUrl,
                    cachedBytes = cachedBytes,
                    totalBytes = totalBytes,
                    durationMs = meta?.optLong("durationMs", 0L) ?: 0L,
                    cachedDurationMs = cachedDurationMs,
                    ownerStorageId = meta?.optString("ownerStorageId", "").orEmpty(),
                    ownerTitle = meta?.optString("ownerTitle", "").orEmpty(),
                    updatedAtMs = meta?.optLong("updatedAtMs", 0L) ?: 0L
                )
            )
        }
        return out.sortedByDescending { it.cachedBytes }
    }

    fun deleteCacheByOwner(context: Context, ownerStorageId: String): Long {
        if (ownerStorageId.isBlank()) return 0L
        val entries = listCachedVideoEntries(context).filter { it.ownerStorageId == ownerStorageId }
        if (entries.isEmpty()) return 0L
        var freed = 0L
        synchronized(lock) {
            val cache = getCache(context)
            for (entry in entries) {
                freed += getCachedBytes(context, entry.cacheKey)
                runCatching { cache.removeResource(entry.cacheKey) }
                runCatching { metaFile(context, entry.cacheKey).delete() }
            }
        }
        return freed
    }

    fun listCachedVideosJson(context: Context): String {
        val cache = getCache(context)
        val allKeys = LinkedHashSet<String>()
        runCatching { allKeys.addAll(cache.keys) }
        getMetaDir(context).listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".json")) {
                val obj = runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrNull()
                val key = obj?.optString("cacheKey", "").orEmpty()
                if (key.isNotBlank()) allKeys.add(key)
            }
        }

        val items = JSONArray()
        var totalBytesAll = 0L
        for (key in allKeys) {
            val cachedBytes = getCachedBytes(context, key)
            if (cachedBytes <= 0L) continue
            totalBytesAll += cachedBytes
            val info = JSONObject(getCacheInfoJson(context, key))
            items.put(info)
        }

        return JSONObject().apply {
            put("ok", true)
            put("count", items.length())
            put("totalCachedBytes", totalBytesAll)
            put("totalCachedMb", Math.round((totalBytesAll / (1024.0 * 1024.0)) * 10.0) / 10.0)
            put("items", items)
        }.toString()
    }

    fun deleteCache(context: Context, cacheKey: String): String {
        val cleanKey = cacheKey.trim()
        if (cleanKey.isEmpty()) {
            return JSONObject().apply {
                put("ok", false)
                put("error", "cacheKey is empty")
            }.toString()
        }
        return synchronized(lock) {
            val before = getCachedBytes(context, cleanKey)
            try {
                getCache(context).removeResource(cleanKey)
                metaFile(context, cleanKey).delete()
                JSONObject().apply {
                    put("ok", true)
                    put("cacheKey", cleanKey)
                    put("freedBytes", before)
                    put("freedMb", Math.round((before / (1024.0 * 1024.0)) * 10.0) / 10.0)
                }.toString()
            } catch (e: Exception) {
                JSONObject().apply {
                    put("ok", false)
                    put("cacheKey", cleanKey)
                    put("error", e.localizedMessage ?: "Failed to delete cache")
                }.toString()
            }
        }
    }

    fun clearAllCache(context: Context): String {
        return synchronized(lock) {
            try {
                val cache = getCache(context)
                val keys = cache.keys.toList()
                var freed = 0L
                for (key in keys) {
                    freed += getCachedBytes(context, key)
                    runCatching { cache.removeResource(key) }
                }
                getMetaDir(context).listFiles()?.forEach { runCatching { it.delete() } }
                JSONObject().apply {
                    put("ok", true)
                    put("removedCount", keys.size)
                    put("freedBytes", freed)
                    put("freedMb", Math.round((freed / (1024.0 * 1024.0)) * 10.0) / 10.0)
                }.toString()
            } catch (e: Exception) {
                JSONObject().apply {
                    put("ok", false)
                    put("error", e.localizedMessage ?: "Failed to clear all cache")
                }.toString()
            }
        }
    }

    private fun probeContentLength(url: String, headers: Map<String, String>): Long {
        return try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("Range", "bytes=0-0")
            headers.forEach { (k, v) -> reqBuilder.header(k, v) }
            probeClient.newCall(reqBuilder.build()).execute().use { resp ->
                val contentRange = resp.header("Content-Range")
                if (!contentRange.isNullOrBlank() && contentRange.contains("/")) {
                    val totalStr = contentRange.substringAfterLast("/").trim()
                    val parsed = totalStr.toLongOrNull()
                    if (parsed != null && parsed > 0L) return parsed
                }
                val contentLength = resp.header("Content-Length")?.toLongOrNull()
                if (contentLength != null && contentLength > 1L) return contentLength
                -1L
            }
        } catch (_: Exception) {
            -1L
        }
    }

    private fun mergeRanges(existing: JSONArray?, newStart: Long, newEnd: Long): JSONArray {
        val list = mutableListOf<Pair<Long, Long>>()
        if (existing != null) {
            for (i in 0 until existing.length()) {
                val obj = existing.optJSONObject(i) ?: continue
                val s = obj.optLong("startMs", -1L)
                val e = obj.optLong("endMs", -1L)
                if (s >= 0L && e > s) list.add(s to e)
            }
        }
        list.add(newStart to newEnd)
        list.sortBy { it.first }

        val merged = mutableListOf<Pair<Long, Long>>()
        for (item in list) {
            if (merged.isEmpty()) {
                merged.add(item)
            } else {
                val last = merged.last()
                // Merge overlapping or adjacent ranges within 5 seconds
                if (item.first <= last.second + 5_000L) {
                    merged[merged.lastIndex] = last.first to maxOf(last.second, item.second)
                } else {
                    merged.add(item)
                }
            }
        }

        val out = JSONArray()
        for ((s, e) in merged) {
            out.put(JSONObject().apply {
                put("startMs", s)
                put("endMs", e)
            })
        }
        return out
    }

    private fun metaFile(context: Context, cacheKey: String): File {
        val safe = sha256Short(cacheKey)
        return File(getMetaDir(context), "$safe.json")
    }

    private fun readMeta(context: Context, cacheKey: String): JSONObject? {
        val f = metaFile(context, cacheKey)
        if (!f.exists() || !f.canRead()) return null
        return runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrNull()
    }

    private fun writeMeta(context: Context, cacheKey: String, obj: JSONObject) {
        runCatching {
            metaFile(context, cacheKey).writeText(obj.toString(), Charsets.UTF_8)
        }
    }

    private fun normalizeUri(raw: String): Uri {
        val trimmed = raw.trim()
        return when {
            trimmed.startsWith("http://", true) ||
                trimmed.startsWith("https://", true) ||
                trimmed.startsWith("content://", true) ||
                trimmed.startsWith("file://", true) -> Uri.parse(trimmed)
            trimmed.startsWith("/") -> Uri.fromFile(File(trimmed))
            else -> Uri.parse(trimmed)
        }
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}
