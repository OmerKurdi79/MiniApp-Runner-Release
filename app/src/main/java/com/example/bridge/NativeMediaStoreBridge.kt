package com.example.bridge

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import android.util.Log
import android.util.LruCache
import android.util.Size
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
import java.util.concurrent.atomic.AtomicLong

/**
 * Fast native Android MediaStore query, change-version tracking, and multi-tier thumbnail engine.
 * Designed so Gallery and Media MiniApps can browse thousands of items with zero Termux/Shizuku overhead
 * and render crisp thumbnails directly via `https://miniapp.local/__thumb__?...` without decoding
 * full-resolution photos into WebView RAM.
 */
object NativeMediaStoreBridge {
    private const val TAG = "NativeMediaStoreBridge"

    const val THUMBNAIL_PATH = "/__thumb__"
    private const val THUMB_CACHE_DIR_NAME = "miniapp_thumbs"
    private const val MAX_MEMORY_CACHE_BYTES = 8 * 1024 * 1024 // 8 MB in-memory LRU
    private const val MAX_DISK_CACHE_BYTES = 60L * 1024L * 1024L // 60 MB on-disk LRU
    private const val DEFAULT_THUMB_SIZE = 320
    private const val MIN_THUMB_SIZE = 64
    private const val MAX_THUMB_SIZE = 1024
    private const val JPEG_QUALITY = 82

    private val observerRegistered = AtomicBoolean(false)
    private val observerRevision = AtomicLong(0L)
    private val lastObserverChangeMs = AtomicLong(0L)

    private val memoryCache = object : LruCache<String, ByteArray>(MAX_MEMORY_CACHE_BYTES) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }

    private val diskPruneRunning = AtomicBoolean(false)
    private val diskWriteCount = AtomicInteger(0)
    private val inFlightDecodeLocks = ConcurrentHashMap<String, Any>()
    private val pruneExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MiniAppThumbPruner").apply { isDaemon = true }
    }
    private val HEX_CHARS = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    data class MediaQueryOptions(
        val type: String = "all",
        val limit: Int = 100,
        val offset: Int = 0,
        val folder: String = "",
        val bucketName: String = "",
        val bucketId: String = "",
        val query: String = "",
        val sort: String = "date_desc",
        val thumbSize: Int = DEFAULT_THUMB_SIZE
    )

    fun ensureContentObserverRegistered(context: Context) {
        if (!observerRegistered.compareAndSet(false, true)) return
        var registeredObserver: ContentObserver? = null
        val appCtx = context.applicationContext
        val resolver = appCtx.contentResolver
        try {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    observerRevision.incrementAndGet()
                    lastObserverChangeMs.set(System.currentTimeMillis())
                }

                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    observerRevision.incrementAndGet()
                    lastObserverChangeMs.set(System.currentTimeMillis())
                }
            }
            registeredObserver = observer
            resolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
            resolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
            resolver.registerContentObserver(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, observer)
        } catch (e: Exception) {
            registeredObserver?.let { runCatching { resolver.unregisterContentObserver(it) } }
            observerRegistered.set(false)
            Log.w(TAG, "Unable to register MediaStore ContentObserver", e)
        }
    }

    fun parseQueryOptions(optionsJson: String?): MediaQueryOptions {
        if (optionsJson.isNullOrBlank()) return MediaQueryOptions()
        val trimmed = optionsJson.trim()
        if (!trimmed.startsWith("{")) {
            return MediaQueryOptions(type = normalizeMediaType(trimmed))
        }
        return try {
            val obj = JSONObject(trimmed)
            MediaQueryOptions(
                type = normalizeMediaType(obj.optString("type", "all")),
                limit = obj.optInt("limit", 100).coerceIn(1, 2000),
                offset = obj.optInt("offset", 0).coerceAtLeast(0),
                folder = obj.optString("folder", "").trim(),
                bucketName = obj.optString("bucketName", obj.optString("bucket", "")).trim(),
                bucketId = obj.optString("bucketId", "").trim(),
                query = obj.optString("query", obj.optString("search", "")).trim(),
                sort = obj.optString("sort", "date_desc").trim().lowercase(Locale.US),
                thumbSize = obj.optInt("thumbSize", DEFAULT_THUMB_SIZE).coerceIn(MIN_THUMB_SIZE, MAX_THUMB_SIZE)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Invalid queryMedia options JSON, using defaults", e)
            MediaQueryOptions()
        }
    }

    fun normalizeMediaType(raw: String?): String {
        return when (raw?.trim()?.lowercase(Locale.US)) {
            "image", "images", "photo", "photos" -> "images"
            "video", "videos" -> "videos"
            "audio", "music", "songs" -> "audio"
            else -> "all"
        }
    }

    /**
     * Fast native MediaStore query supporting images, videos, audio, or all combined,
     * sorted newest-first by default with pagination, folder/bucket filter, and filename search.
     */
    fun queryMedia(context: Context, options: MediaQueryOptions): JSONObject {
        ensureContentObserverRegistered(context)
        val out = JSONObject()
        val itemsArr = JSONArray()

        try {
            val (collectionUri, isFilesTable) = collectionUriForType(options.type)
            val projection = buildProjection(isFilesTable)
            val selectionParts = mutableListOf<String>()
            val selectionArgs = mutableListOf<String>()

            if (isFilesTable) {
                selectionParts.add(
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (" +
                        "${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}," +
                        "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}," +
                        "${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO})"
                )
            }

            if (options.bucketId.isNotBlank()) {
                selectionParts.add("${MediaStore.MediaColumns.BUCKET_ID} = ?")
                selectionArgs.add(options.bucketId)
            }
            if (options.bucketName.isNotBlank()) {
                selectionParts.add("${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ?")
                selectionArgs.add(options.bucketName)
            }
            if (options.folder.isNotBlank()) {
                val normalizedFolder = options.folder.trimEnd('/')
                if (normalizedFolder.contains('/')) {
                    @Suppress("DEPRECATION")
                    selectionParts.add("${MediaStore.MediaColumns.DATA} LIKE ?")
                    selectionArgs.add("$normalizedFolder/%")
                } else {
                    @Suppress("DEPRECATION")
                    selectionParts.add(
                        "(${MediaStore.MediaColumns.BUCKET_DISPLAY_NAME} = ? OR ${MediaStore.MediaColumns.DATA} LIKE ?)"
                    )
                    selectionArgs.add(normalizedFolder)
                    selectionArgs.add("%/$normalizedFolder/%")
                }
            }
            if (options.query.isNotBlank()) {
                selectionParts.add("${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
                selectionArgs.add("%${options.query}%")
            }

            val selection = if (selectionParts.isEmpty()) null else selectionParts.joinToString(" AND ")
            val argsArray = if (selectionArgs.isEmpty()) null else selectionArgs.toTypedArray()

            // Query total matching count fast (lightweight _ID-only projection)
            val totalCount = queryCount(context.contentResolver, collectionUri, selection, argsArray)

            val cursor = queryWithPagination(
                resolver = context.contentResolver,
                uri = collectionUri,
                projection = projection,
                selection = selection,
                selectionArgs = argsArray,
                sort = options.sort,
                limit = options.limit,
                offset = options.offset
            )

            cursor?.use { c ->
                val idCol = c.getColumnIndex(MediaStore.MediaColumns._ID)
                val nameCol = c.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val mimeCol = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                val sizeCol = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val modCol = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val addedCol = c.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                val widthCol = c.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                val heightCol = c.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
                val durationCol = c.getColumnIndex(MediaStore.MediaColumns.DURATION)
                val bucketIdCol = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_ID)
                val bucketNameCol = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                @Suppress("DEPRECATION")
                val dataCol = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    c.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                } else {
                    -1
                }
                val mediaTypeCol = if (isFilesTable) {
                    c.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
                } else {
                    -1
                }

                // On API < 30 pagination wasn't pushed to SQL; advance cursor to offset safely
                val needsManualSlice = Build.VERSION.SDK_INT < Build.VERSION_CODES.R
                if (needsManualSlice) {
                    if (options.offset > 0 && !c.moveToPosition(options.offset - 1)) {
                        // offset beyond end of cursor
                        return@use
                    }
                }

                var collected = 0
                while (c.moveToNext()) {
                    if (needsManualSlice && collected >= options.limit) break

                    val id = if (idCol >= 0) c.getLong(idCol) else -1L
                    val name = if (nameCol >= 0) c.getString(nameCol).orEmpty() else ""
                    val mime = if (mimeCol >= 0) c.getString(mimeCol).orEmpty() else ""
                    val size = if (sizeCol >= 0) c.getLong(sizeCol) else 0L
                    val rawMod = if (modCol >= 0) c.getLong(modCol) else 0L
                    val rawAdded = if (addedCol >= 0) c.getLong(addedCol) else 0L
                    val dateModifiedMs = normalizeTimestampMs(rawMod)
                    val dateAddedMs = normalizeTimestampMs(rawAdded)
                    val width = if (widthCol >= 0) c.getInt(widthCol) else 0
                    val height = if (heightCol >= 0) c.getInt(heightCol) else 0
                    val durationMs = if (durationCol >= 0) c.getLong(durationCol) else 0L
                    val bucketId = if (bucketIdCol >= 0) c.getString(bucketIdCol).orEmpty() else ""
                    val bucketName = if (bucketNameCol >= 0) c.getString(bucketNameCol).orEmpty() else ""
                    val filePath = if (dataCol >= 0) c.getString(dataCol).orEmpty() else ""
                    val relativePath = if (relPathCol >= 0) c.getString(relPathCol).orEmpty() else ""

                    val itemType = resolveItemMediaType(options.type, isFilesTable, mediaTypeCol, c, mime)
                    val contentUri = buildItemContentUri(id, itemType, collectionUri).toString()
                    val folderPath = when {
                        filePath.isNotBlank() -> File(filePath).parent.orEmpty()
                        relativePath.isNotBlank() -> relativePath.trimEnd('/')
                        else -> bucketName
                    }
                    val effectiveBucketName = bucketName.ifBlank {
                        folderPath.substringAfterLast('/', "")
                    }
                    val thumbUrl = buildThumbnailUrl(
                        contentUriOrPath = contentUri.ifBlank { filePath },
                        size = options.thumbSize,
                        mediaType = itemType,
                        dateModifiedMs = dateModifiedMs,
                        fallbackPath = filePath
                    )

                    itemsArr.put(
                        JSONObject().apply {
                            put("id", id)
                            put("type", itemType)
                            put("contentUri", contentUri)
                            put("thumbnailUrl", thumbUrl)
                            put("path", filePath)
                            put("name", name.ifBlank { File(filePath).name })
                            put("folder", folderPath)
                            put("bucketId", bucketId)
                            put("bucketName", effectiveBucketName)
                            put("mimeType", mime)
                            put("size", size)
                            put("dateModified", dateModifiedMs)
                            put("dateAdded", dateAddedMs)
                            put("durationMs", durationMs)
                            put("width", width)
                            put("height", height)
                        }
                    )
                    collected++
                }
            }

            val resolvedTotal = if (totalCount >= 0) totalCount else (options.offset + itemsArr.length())
            out.put("ok", true)
            out.put("type", options.type)
            out.put("items", itemsArr)
            out.put("count", itemsArr.length())
            out.put("totalCount", resolvedTotal)
            out.put("limit", options.limit)
            out.put("offset", options.offset)
            out.put("hasMore", (options.offset + itemsArr.length()) < resolvedTotal)
            out.put("observerRevision", observerRevision.get())
        } catch (se: SecurityException) {
            Log.w(TAG, "MediaStore permission error", se)
            out.put("ok", false)
            out.put("items", itemsArr)
            out.put("totalCount", 0)
            out.put("hasMore", false)
            out.put("error", "Media permission denied: ${se.message}")
        } catch (e: Exception) {
            Log.e(TAG, "queryMedia error", e)
            out.put("ok", false)
            out.put("items", itemsArr)
            out.put("totalCount", 0)
            out.put("hasMore", false)
            out.put("error", e.message ?: "MediaStore query failed")
        }

        return out
    }

    /**
     * Returns distinct media buckets/folders with item count, latest modified time, and cover thumbnail URL.
     */
    fun queryMediaFolders(context: Context, typeRaw: String? = "all"): JSONObject {
        ensureContentObserverRegistered(context)
        val type = normalizeMediaType(typeRaw)
        val out = JSONObject()
        val foldersArr = JSONArray()

        try {
            val (collectionUri, isFilesTable) = collectionUriForType(type)
            val projectionList = mutableListOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.BUCKET_ID,
                MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.MIME_TYPE,
                @Suppress("DEPRECATION")
                MediaStore.MediaColumns.DATA
            )
            if (isFilesTable) {
                projectionList.add(MediaStore.Files.FileColumns.MEDIA_TYPE)
            }
            val selection = if (isFilesTable) {
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (" +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}," +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}," +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO})"
            } else {
                null
            }

            data class BucketAgg(
                val bucketId: String,
                val bucketName: String,
                val folderPath: String,
                var count: Int,
                val latestModifiedMs: Long,
                val coverThumbnailUrl: String
            )

            val buckets = LinkedHashMap<String, BucketAgg>()
            val cursor = queryWithPagination(
                resolver = context.contentResolver,
                uri = collectionUri,
                projection = projectionList.toTypedArray(),
                selection = selection,
                selectionArgs = null,
                sort = "date_desc",
                limit = 0,
                offset = 0
            )

            cursor?.use { c ->
                val idCol = c.getColumnIndex(MediaStore.MediaColumns._ID)
                val bucketIdCol = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_ID)
                val bucketNameCol = c.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)
                val modCol = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                val mimeCol = c.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                @Suppress("DEPRECATION")
                val dataCol = c.getColumnIndex(MediaStore.MediaColumns.DATA)
                val mediaTypeCol = if (isFilesTable) c.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE) else -1

                while (c.moveToNext()) {
                    val filePath = if (dataCol >= 0) c.getString(dataCol).orEmpty() else ""
                    val folderPath = if (filePath.isNotBlank()) File(filePath).parent.orEmpty() else ""
                    val bucketId = if (bucketIdCol >= 0) c.getString(bucketIdCol).orEmpty() else ""
                    val bucketName = if (bucketNameCol >= 0) c.getString(bucketNameCol).orEmpty() else ""
                    val key = bucketId.ifBlank { folderPath.ifBlank { bucketName.ifBlank { "other" } } }

                    val existing = buckets[key]
                    if (existing != null) {
                        existing.count++
                    } else {
                        val id = if (idCol >= 0) c.getLong(idCol) else -1L
                        val mime = if (mimeCol >= 0) c.getString(mimeCol).orEmpty() else ""
                        val dateModMs = normalizeTimestampMs(if (modCol >= 0) c.getLong(modCol) else 0L)
                        val itemType = resolveItemMediaType(type, isFilesTable, mediaTypeCol, c, mime)
                        val contentUri = buildItemContentUri(id, itemType, collectionUri).toString()
                        val coverThumb = buildThumbnailUrl(
                            contentUriOrPath = contentUri.ifBlank { filePath },
                            size = DEFAULT_THUMB_SIZE,
                            mediaType = itemType,
                            dateModifiedMs = dateModMs,
                            fallbackPath = filePath
                        )
                        val displayBucket = bucketName.ifBlank {
                            folderPath.substringAfterLast('/', "Storage")
                        }
                        buckets[key] = BucketAgg(
                            bucketId = bucketId,
                            bucketName = displayBucket,
                            folderPath = folderPath,
                            count = 1,
                            latestModifiedMs = dateModMs,
                            coverThumbnailUrl = coverThumb
                        )
                    }
                }
            }

            for (agg in buckets.values) {
                foldersArr.put(
                    JSONObject().apply {
                        put("bucketId", agg.bucketId)
                        put("bucketName", agg.bucketName)
                        put("folder", agg.folderPath)
                        put("count", agg.count)
                        put("latestModified", agg.latestModifiedMs)
                        put("coverThumbnailUrl", agg.coverThumbnailUrl)
                    }
                )
            }
            out.put("ok", true)
            out.put("type", type)
            out.put("folders", foldersArr)
            out.put("count", foldersArr.length())
        } catch (e: Exception) {
            Log.e(TAG, "queryMediaFolders error", e)
            out.put("ok", false)
            out.put("folders", foldersArr)
            out.put("error", e.message ?: "Failed querying media folders")
        }

        return out
    }

    /**
     * Lightweight ~5-20ms MediaStore version fingerprint combining cursor count, latest DATE_MODIFIED,
     * latest _ID, and the live ContentObserver revision counter so MiniApps can auto-refresh on focus.
     */
    fun getMediaStoreVersion(context: Context, typeRaw: String? = "all"): JSONObject {
        ensureContentObserverRegistered(context)
        val type = normalizeMediaType(typeRaw)
        val out = JSONObject()
        val obsRev = observerRevision.get()
        val obsChangedAt = lastObserverChangeMs.get()

        try {
            val (collectionUri, isFilesTable) = collectionUriForType(type)
            val selection = if (isFilesTable) {
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (" +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE}," +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO}," +
                    "${MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO})"
            } else {
                null
            }

            val totalCount = queryCount(context.contentResolver, collectionUri, selection, null).coerceAtLeast(0)
            var maxModifiedMs = 0L
            var latestId = 0L

            val topCursor = queryWithPagination(
                resolver = context.contentResolver,
                uri = collectionUri,
                projection = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_MODIFIED),
                selection = selection,
                selectionArgs = null,
                sort = "date_desc",
                limit = 1,
                offset = 0
            )
            topCursor?.use { c ->
                if (c.moveToFirst()) {
                    val idIdx = c.getColumnIndex(MediaStore.MediaColumns._ID)
                    val modIdx = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
                    if (idIdx >= 0) latestId = c.getLong(idIdx)
                    if (modIdx >= 0) maxModifiedMs = normalizeTimestampMs(c.getLong(modIdx))
                }
            }

            val versionToken = "$type:$totalCount:$maxModifiedMs:$latestId:$obsRev"
            out.put("ok", true)
            out.put("type", type)
            out.put("count", totalCount)
            out.put("maxDateModified", maxModifiedMs)
            out.put("latestId", latestId)
            out.put("observerRevision", obsRev)
            out.put("lastObserverChangeMs", obsChangedAt)
            out.put("version", versionToken)
        } catch (e: Exception) {
            Log.w(TAG, "getMediaStoreVersion error", e)
            out.put("ok", false)
            out.put("type", type)
            out.put("observerRevision", obsRev)
            out.put("version", "$type:err:$obsRev")
            out.put("error", e.message ?: "Version check failed")
        }
        return out
    }

    // =========================================================================
    // INSTANT MULTI-TIER THUMBNAIL ENGINE
    // =========================================================================

    fun buildThumbnailUrl(
        contentUriOrPath: String,
        size: Int = DEFAULT_THUMB_SIZE,
        mediaType: String = "",
        dateModifiedMs: Long = 0L,
        fallbackPath: String = ""
    ): String {
        val clampedSize = size.coerceIn(MIN_THUMB_SIZE, MAX_THUMB_SIZE)
        val builder = Uri.parse("${WebAppActivity.VIRTUAL_ORIGIN}$THUMBNAIL_PATH").buildUpon()
            .appendQueryParameter("size", clampedSize.toString())

        val trimmed = contentUriOrPath.trim()
        if (trimmed.startsWith("content://", ignoreCase = true)) {
            builder.appendQueryParameter("uri", trimmed)
            if (fallbackPath.isNotBlank()) {
                builder.appendQueryParameter("path", fallbackPath)
            }
        } else if (trimmed.isNotBlank()) {
            builder.appendQueryParameter("path", trimmed.removePrefix("file://"))
        }
        if (mediaType.isNotBlank()) {
            builder.appendQueryParameter("type", mediaType.lowercase(Locale.US))
        }
        if (dateModifiedMs > 0L) {
            builder.appendQueryParameter("m", dateModifiedMs.toString())
        }
        return builder.build().toString()
    }

    /**
     * Handles `https://miniapp.local/__thumb__?...` requests directly inside WebView's
     * background `shouldInterceptRequest` thread pool for zero-copy native image streaming.
     */
    fun handleThumbnailRequest(context: Context, uri: Uri): WebResourceResponse {
        val corsHeaders = mutableMapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
            "Access-Control-Allow-Headers" to "*"
        )

        val contentUriStr = uri.getQueryParameter("uri").orEmpty().trim()
        val filePathStr = uri.getQueryParameter("path").orEmpty().trim()
        val mediaType = uri.getQueryParameter("type").orEmpty().trim().lowercase(Locale.US)
        val size = (uri.getQueryParameter("size")?.toIntOrNull() ?: DEFAULT_THUMB_SIZE)
            .coerceIn(MIN_THUMB_SIZE, MAX_THUMB_SIZE)
        val modifiedStamp = uri.getQueryParameter("m").orEmpty().trim()

        val bytes = loadThumbnailBytes(
            context = context,
            contentUriStr = contentUriStr,
            filePathStr = filePathStr,
            mediaTypeHint = mediaType,
            size = size,
            modifiedStamp = modifiedStamp
        )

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
            "image/jpeg",
            null,
            200,
            "OK",
            corsHeaders,
            ByteArrayInputStream(bytes)
        )
    }

    fun getThumbnailDataUrl(
        context: Context,
        pathOrUri: String,
        size: Int = DEFAULT_THUMB_SIZE,
        mediaTypeHint: String = ""
    ): String {
        val trimmed = pathOrUri.trim()
        if (trimmed.isBlank()) return ""
        val isContent = trimmed.startsWith("content://", ignoreCase = true)
        val path = if (isContent) "" else trimmed.removePrefix("file://").substringBefore("?").substringBefore("#")
        val stamp = if (path.isNotBlank()) File(path).takeIf { it.exists() }?.lastModified()?.toString().orEmpty() else ""
        val bytes = loadThumbnailBytes(
            context = context,
            contentUriStr = if (isContent) trimmed else "",
            filePathStr = path,
            mediaTypeHint = mediaTypeHint,
            size = size.coerceIn(MIN_THUMB_SIZE, MAX_THUMB_SIZE),
            modifiedStamp = stamp
        ) ?: return ""
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun loadThumbnailBytes(
        context: Context,
        contentUriStr: String,
        filePathStr: String,
        mediaTypeHint: String = "",
        size: Int = DEFAULT_THUMB_SIZE,
        modifiedStamp: String = ""
    ): ByteArray? {
        val clampedSize = size.coerceIn(MIN_THUMB_SIZE, MAX_THUMB_SIZE)
        val cleanPath = Uri.decode(filePathStr.removePrefix("file://").substringBefore("?").substringBefore("#")).trim()
        val effectiveStamp = modifiedStamp.ifBlank {
            if (cleanPath.isNotBlank()) File(cleanPath).takeIf { it.exists() }?.lastModified()?.toString().orEmpty() else ""
        }

        val cacheKey = sha256Hex("$contentUriStr|$cleanPath|$mediaTypeHint|$clampedSize|$effectiveStamp")

        // Tier 1: In-memory LruCache (<1ms)
        memoryCache.get(cacheKey)?.let { return it }

        val decodeLock = inFlightDecodeLocks.computeIfAbsent(cacheKey) { Any() }
        try {
            synchronized(decodeLock) {
                // Re-check Tier 1 in case a parallel thread just decoded this key
                memoryCache.get(cacheKey)?.let { return it }

                // Tier 2: Persistent disk thumbnail cache (~1-3ms)
                val cacheDir = File(context.applicationContext.cacheDir, THUMB_CACHE_DIR_NAME)
                val diskFile = File(cacheDir, "$cacheKey.jpg")
                if (diskFile.exists() && diskFile.isFile && diskFile.length() > 0L) {
                    try {
                        val cachedBytes = diskFile.readBytes()
                        if (cachedBytes.isNotEmpty()) {
                            memoryCache.put(cacheKey, cachedBytes)
                            return cachedBytes
                        }
                    } catch (_: Exception) {}
                }

                // Tier 3: Decode / generate thumbnail via ContentResolver.loadThumbnail or ThumbnailUtils
                val bitmap = decodeThumbnailBitmap(
                    context = context.applicationContext,
                    contentUriStr = contentUriStr,
                    filePath = cleanPath,
                    mediaTypeHint = mediaTypeHint,
                    size = clampedSize
                ) ?: return null

                val jpegBytes = try {
                    val baos = ByteArrayOutputStream(16 * 1024)
                    bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, baos)
                    baos.toByteArray()
                } catch (e: Exception) {
                    Log.w(TAG, "Failed compressing thumbnail bitmap", e)
                    null
                } finally {
                    try {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    } catch (_: Exception) {}
                }

                if (jpegBytes == null || jpegBytes.isEmpty()) return null

                memoryCache.put(cacheKey, jpegBytes)
                writeThumbnailDiskCache(cacheDir, diskFile, jpegBytes)
                return jpegBytes
            }
        } finally {
            inFlightDecodeLocks.remove(cacheKey, decodeLock)
        }
    }

    fun trimMemoryCache() {
        memoryCache.evictAll()
    }

    fun clearThumbnailCache(context: Context): Boolean {
        return try {
            memoryCache.evictAll()
            val cacheDir = File(context.applicationContext.cacheDir, THUMB_CACHE_DIR_NAME)
            if (cacheDir.exists()) {
                cacheDir.deleteRecursively()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "clearThumbnailCache failed", e)
            false
        }
    }

    private fun decodeThumbnailBitmap(
        context: Context,
        contentUriStr: String,
        filePath: String,
        mediaTypeHint: String,
        size: Int
    ): Bitmap? {
        val contentUri = contentUriStr.takeIf { it.startsWith("content://", ignoreCase = true) }?.let {
            try { Uri.parse(it) } catch (_: Exception) { null }
        }
        val file = filePath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() && it.isFile && it.canRead() }
        val inferredType = inferMediaCategory(mediaTypeHint, file?.name ?: contentUriStr)

        // Fast path on Android 10+: OS-managed hardware-accelerated MediaStore thumbnail
        if (contentUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                return context.contentResolver.loadThumbnail(contentUri, Size(size, size), null)
            } catch (_: Exception) {
                // Fall through cleanly to local/stream decoders
            }
        }

        return when (inferredType) {
            "audio" -> decodeAudioArtBitmap(context, contentUri, file, size)
            "video" -> decodeVideoThumbnailBitmap(context, contentUri, file, size)
            else -> decodeImageThumbnailBitmap(context, contentUri, file, size)
        }
    }

    private fun decodeImageThumbnailBitmap(
        context: Context,
        contentUri: Uri?,
        file: File?,
        size: Int
    ): Bitmap? {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (file != null) {
                BitmapFactory.decodeFile(file.absolutePath, bounds)
            } else if (contentUri != null) {
                context.contentResolver.openInputStream(contentUri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, bounds)
                }
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, size, size)
            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            var decoded = if (file != null) {
                BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
            } else if (contentUri != null) {
                context.contentResolver.openInputStream(contentUri)?.use { input ->
                    BitmapFactory.decodeStream(input, null, decodeOpts)
                }
            } else {
                null
            } ?: return null

            decoded = applyExifOrientation(decoded, file, context, contentUri)
            return scaleBitmapToMax(decoded, size)
        } catch (e: Exception) {
            Log.d(TAG, "Image thumbnail decode failed for ${file?.path ?: contentUri}", e)
            return null
        }
    }

    private fun decodeVideoThumbnailBitmap(
        context: Context,
        contentUri: Uri?,
        file: File?,
        size: Int
    ): Bitmap? {
        if (file != null) {
            try {
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ThumbnailUtils.createVideoThumbnail(file, Size(size, size), null)
                } else {
                    @Suppress("DEPRECATION")
                    ThumbnailUtils.createVideoThumbnail(file.absolutePath, MediaStore.Images.Thumbnails.MINI_KIND)
                }
                if (bmp != null) return scaleBitmapToMax(bmp, size)
            } catch (_: Exception) {}
        }

        val retriever = MediaMetadataRetriever()
        return try {
            if (file != null) {
                retriever.setDataSource(file.absolutePath)
            } else if (contentUri != null) {
                retriever.setDataSource(context, contentUri)
            } else {
                return null
            }
            val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    size,
                    size
                ) ?: retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    size,
                    size
                )
            } else {
                retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L)
            }
            frame?.let { scaleBitmapToMax(it, size) }
        } catch (e: Exception) {
            Log.d(TAG, "Video thumbnail decode failed for ${file?.path ?: contentUri}", e)
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    private fun decodeAudioArtBitmap(
        context: Context,
        contentUri: Uri?,
        file: File?,
        size: Int
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            if (file != null) {
                retriever.setDataSource(file.absolutePath)
            } else if (contentUri != null) {
                retriever.setDataSource(context, contentUri)
            } else {
                return null
            }
            val art = retriever.embeddedPicture ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(art, 0, art.size, bounds)
            val opts = BitmapFactory.Options().apply {
                inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, size, size)
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bmp = BitmapFactory.decodeByteArray(art, 0, art.size, opts) ?: return null
            scaleBitmapToMax(bmp, size)
        } catch (e: Exception) {
            Log.d(TAG, "Audio album art decode failed", e)
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    private fun applyExifOrientation(
        source: Bitmap,
        file: File?,
        context: Context,
        contentUri: Uri?
    ): Bitmap {
        val ext = file?.extension?.lowercase(Locale.US).orEmpty()
        if (ext == "gif" || ext == "bmp") {
            return source
        }
        val orientation = try {
            val exif = when {
                file != null -> ExifInterface(file.absolutePath)
                contentUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N -> {
                    context.contentResolver.openInputStream(contentUri)?.use { ExifInterface(it) }
                }
                else -> null
            }
            exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return source
        }
        return try {
            val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            if (rotated !== source) source.recycle()
            rotated
        } catch (_: Exception) {
            source
        }
    }

    private fun scaleBitmapToMax(source: Bitmap, maxDim: Int): Bitmap {
        val w = source.width
        val h = source.height
        if (w <= maxDim && h <= maxDim) return source
        val ratio = minOf(maxDim.toFloat() / w.toFloat(), maxDim.toFloat() / h.toFloat())
        val targetW = (w * ratio).toInt().coerceAtLeast(1)
        val targetH = (h * ratio).toInt().coerceAtLeast(1)
        return try {
            val scaled = Bitmap.createScaledBitmap(source, targetW, targetH, true)
            if (scaled !== source) source.recycle()
            scaled
        } catch (_: Exception) {
            source
        }
    }

    private fun calculateInSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        var inSampleSize = 1
        if (srcH > reqH || srcW > reqW) {
            val halfH = srcH / 2
            val halfW = srcW / 2
            while ((halfH / inSampleSize) >= reqH && (halfW / inSampleSize) >= reqW) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun writeThumbnailDiskCache(cacheDir: File, targetFile: File, bytes: ByteArray) {
        var tmp: File? = null
        try {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val candidate = File(cacheDir, "${targetFile.name}.${Thread.currentThread().id}.${System.nanoTime()}.tmp")
            tmp = candidate
            candidate.writeBytes(bytes)
            if (!candidate.renameTo(targetFile)) {
                targetFile.writeBytes(bytes)
                candidate.delete()
            }
            if (diskWriteCount.incrementAndGet() % 50 == 0) {
                scheduleDiskCachePrune(cacheDir)
            }
        } catch (_: Exception) {
            runCatching { tmp?.delete() }
        }
    }

    private fun scheduleDiskCachePrune(cacheDir: File) {
        if (!diskPruneRunning.compareAndSet(false, true)) return
        pruneExecutor.execute {
            try {
                pruneDiskCacheIfNeeded(cacheDir)
            } finally {
                diskPruneRunning.set(false)
            }
        }
    }

    private fun pruneDiskCacheIfNeeded(cacheDir: File) {
        try {
            val rawFiles = cacheDir.listFiles() ?: return
            data class CachedFileStat(val file: File, val length: Long, val lastModified: Long)
            val stats = ArrayList<CachedFileStat>(rawFiles.size)
            var total = 0L
            for (f in rawFiles) {
                if (!f.isFile) continue
                val len = f.length()
                total += len
                stats.add(CachedFileStat(f, len, f.lastModified()))
            }
            if (total <= MAX_DISK_CACHE_BYTES) return
            val targetBytes = (MAX_DISK_CACHE_BYTES * 3L) / 4L
            stats.sortBy { it.lastModified }
            for (entry in stats) {
                if (total <= targetBytes) break
                if (entry.file.delete()) {
                    total -= entry.length
                }
            }
        } catch (_: Exception) {}
    }

    // =========================================================================
    // INTERNAL MEDIASTORE QUERY HELPERS
    // =========================================================================

    private fun collectionUriForType(type: String): Pair<Uri, Boolean> {
        return when (type) {
            "images" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to false
            "videos" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to false
            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to false
            else -> MediaStore.Files.getContentUri("external") to true
        }
    }

    private fun buildProjection(isFilesTable: Boolean): Array<String> {
        val cols = mutableListOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            @Suppress("DEPRECATION")
            MediaStore.MediaColumns.DATA
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cols.add(MediaStore.MediaColumns.RELATIVE_PATH)
        }
        if (isFilesTable) {
            cols.add(MediaStore.Files.FileColumns.MEDIA_TYPE)
        }
        return cols.toTypedArray()
    }

    private fun queryCount(
        resolver: ContentResolver,
        uri: Uri,
        selection: String?,
        selectionArgs: Array<String>?
    ): Int {
        return try {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), selection, selectionArgs, null)?.use { it.count } ?: 0
        } catch (_: Exception) {
            -1
        }
    }

    private fun queryWithPagination(
        resolver: ContentResolver,
        uri: Uri,
        projection: Array<String>,
        selection: String?,
        selectionArgs: Array<String>?,
        sort: String,
        limit: Int,
        offset: Int
    ): Cursor? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val queryArgs = Bundle().apply {
                if (!selection.isNullOrBlank()) {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                }
                if (selectionArgs != null) {
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                }
                val (sortCols, sortDir) = sortSpecForBundle(sort)
                putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, sortCols)
                putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, sortDir)
                if (limit > 0) {
                    putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
                    putInt(ContentResolver.QUERY_ARG_OFFSET, offset.coerceAtLeast(0))
                }
            }
            return resolver.query(uri, projection, queryArgs, null)
        }

        val orderBy = sortOrderSql(sort)
        return resolver.query(uri, projection, selection, selectionArgs, orderBy)
    }

    private fun sortSpecForBundle(sort: String): Pair<Array<String>, Int> {
        return when (sort) {
            "date_asc" -> arrayOf(MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns._ID) to
                ContentResolver.QUERY_SORT_DIRECTION_ASCENDING
            "name_asc" -> arrayOf(MediaStore.MediaColumns.DISPLAY_NAME) to
                ContentResolver.QUERY_SORT_DIRECTION_ASCENDING
            "name_desc" -> arrayOf(MediaStore.MediaColumns.DISPLAY_NAME) to
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING
            "size_desc" -> arrayOf(MediaStore.MediaColumns.SIZE) to
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING
            "size_asc" -> arrayOf(MediaStore.MediaColumns.SIZE) to
                ContentResolver.QUERY_SORT_DIRECTION_ASCENDING
            else -> arrayOf(MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns._ID) to
                ContentResolver.QUERY_SORT_DIRECTION_DESCENDING
        }
    }

    private fun sortOrderSql(sort: String): String {
        return when (sort) {
            "date_asc" -> "${MediaStore.MediaColumns.DATE_MODIFIED} ASC, ${MediaStore.MediaColumns._ID} ASC"
            "name_asc" -> "${MediaStore.MediaColumns.DISPLAY_NAME} COLLATE NOCASE ASC"
            "name_desc" -> "${MediaStore.MediaColumns.DISPLAY_NAME} COLLATE NOCASE DESC"
            "size_desc" -> "${MediaStore.MediaColumns.SIZE} DESC"
            "size_asc" -> "${MediaStore.MediaColumns.SIZE} ASC"
            else -> "${MediaStore.MediaColumns.DATE_MODIFIED} DESC, ${MediaStore.MediaColumns._ID} DESC"
        }
    }

    private fun resolveItemMediaType(
        queryType: String,
        isFilesTable: Boolean,
        mediaTypeCol: Int,
        cursor: Cursor,
        mime: String
    ): String {
        if (isFilesTable && mediaTypeCol >= 0) {
            return when (cursor.getInt(mediaTypeCol)) {
                MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> "image"
                MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> "video"
                MediaStore.Files.FileColumns.MEDIA_TYPE_AUDIO -> "audio"
                else -> inferMediaCategory("", mime)
            }
        }
        return when (queryType) {
            "images" -> "image"
            "videos" -> "video"
            "audio" -> "audio"
            else -> inferMediaCategory("", mime)
        }
    }

    private fun buildItemContentUri(id: Long, itemType: String, fallbackCollection: Uri): Uri {
        if (id < 0L) return fallbackCollection
        val base = when (itemType) {
            "image" -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            "video" -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            "audio" -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
            else -> fallbackCollection
        }
        return ContentUris.withAppendedId(base, id)
    }

    private fun inferMediaCategory(hint: String, nameOrMime: String): String {
        val h = hint.lowercase(Locale.US)
        if (h == "video" || h == "videos") return "video"
        if (h == "audio" || h == "music") return "audio"
        if (h == "image" || h == "images") return "image"

        val lower = nameOrMime.lowercase(Locale.US)
        return when {
            lower.startsWith("video/") ||
                lower.endsWith(".mp4") || lower.endsWith(".mkv") || lower.endsWith(".webm") ||
                lower.endsWith(".mov") || lower.endsWith(".avi") || lower.endsWith(".3gp") ||
                lower.endsWith(".m4v") || lower.endsWith(".ts") -> "video"
            lower.startsWith("audio/") ||
                lower.endsWith(".mp3") || lower.endsWith(".m4a") || lower.endsWith(".flac") ||
                lower.endsWith(".wav") || lower.endsWith(".ogg") || lower.endsWith(".aac") ||
                lower.endsWith(".opus") -> "audio"
            else -> "image"
        }
    }

    private fun normalizeTimestampMs(raw: Long): Long {
        if (raw <= 0L) return 0L
        return if (raw < 10_000_000_000L) raw * 1000L else raw
    }

    private val sha256ThreadLocal = object : ThreadLocal<MessageDigest>() {
        override fun initialValue(): MessageDigest = MessageDigest.getInstance("SHA-256")
    }

    private fun sha256Hex(input: String): String {
        return try {
            val md = sha256ThreadLocal.get() ?: MessageDigest.getInstance("SHA-256")
            md.reset()
            val digest = md.digest(input.toByteArray(Charsets.UTF_8))
            val chars = CharArray(32)
            for (i in 0 until 16) {
                val b = digest[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[b ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[b and 0x0F]
            }
            String(chars)
        } catch (_: Exception) {
            Integer.toHexString(input.hashCode())
        }
    }
}
