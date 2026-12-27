package com.example.download

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.webkit.CookieManager
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ResumableDownloadRecord(
    val id: String,
    val url: String,
    val fileName: String,
    val mimeType: String = "application/octet-stream",
    val headersJson: String = "",
    val partPath: String = "",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val etag: String = "",
    val lastModified: String = "",
    val status: String = STATUS_PENDING,
    val localUri: String = "",
    val error: String = "",
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("fileName", fileName)
        put("mimeType", mimeType)
        put("headersJson", headersJson)
        put("partPath", partPath)
        put("downloadedBytes", downloadedBytes)
        put("totalBytes", totalBytes)
        put("progress", ResumableDownloadManager.computeProgressPercent(downloadedBytes, totalBytes, status))
        put("etag", etag)
        put("lastModified", lastModified)
        put("status", status)
        put("localUri", localUri)
        put("error", error)
        put("updatedAtMs", updatedAtMs)
    }

    fun toPublicJson(): JSONObject = JSONObject().apply {
        put("ok", status != STATUS_FAILED && status != STATUS_CANCELLED)
        put("id", id)
        put("url", url)
        put("fileName", fileName)
        put("mimeType", mimeType)
        put("downloadedBytes", downloadedBytes)
        put("totalBytes", totalBytes)
        put("progress", ResumableDownloadManager.computeProgressPercent(downloadedBytes, totalBytes, status))
        put("status", status)
        put("localUri", localUri)
        put("error", error)
        put("updatedAtMs", updatedAtMs)
    }

    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_DOWNLOADING = "downloading"
        const val STATUS_PAUSED = "paused"
        const val STATUS_COMPLETED = "completed"
        const val STATUS_FAILED = "failed"
        const val STATUS_CANCELLED = "cancelled"

        fun fromJson(raw: String): ResumableDownloadRecord? {
            return try {
                val obj = JSONObject(raw)
                val id = obj.optString("id", "").trim()
                val url = obj.optString("url", "").trim()
                if (id.isEmpty() || url.isEmpty()) return null
                ResumableDownloadRecord(
                    id = id,
                    url = url,
                    fileName = obj.optString("fileName", "download"),
                    mimeType = obj.optString("mimeType", "application/octet-stream"),
                    headersJson = obj.optString("headersJson", ""),
                    partPath = obj.optString("partPath", ""),
                    downloadedBytes = obj.optLong("downloadedBytes", 0L).coerceAtLeast(0L),
                    totalBytes = obj.optLong("totalBytes", -1L),
                    etag = obj.optString("etag", ""),
                    lastModified = obj.optString("lastModified", ""),
                    status = obj.optString("status", STATUS_PENDING),
                    localUri = obj.optString("localUri", ""),
                    error = obj.optString("error", ""),
                    updatedAtMs = obj.optLong("updatedAtMs", System.currentTimeMillis())
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * Headless HTTP Range resumable download state store and public API.
 * Keeps [NativeDownloadHelper] (`DownloadManager`) untouched as the default.
 */
object ResumableDownloadManager {
    private const val TAG = "ResumableDownloadMgr"
    internal const val PREFS_NAME = "miniapp_resumable_downloads"
    private const val KEY_PREFIX = "dl_"
    private const val TEMP_DIR_NAME = "resumable_downloads"
    private const val MAX_STORED_RECORDS = 50
    private val INVALID_FILENAME_CHARS_REGEX = Regex("[\\\\/:*?\"<>|\\r\\n]")
    private val CONTENT_RANGE_TOTAL_REGEX = Regex("^bytes\\s+\\d+-\\d+/(\\d+|\\*)$", RegexOption.IGNORE_CASE)
    private val CONTENT_RANGE_UNSAT_REGEX = Regex("^bytes\\s+\\*/(\\d+)$", RegexOption.IGNORE_CASE)

    private val lock = Any()
    private val activeCache = ConcurrentHashMap<String, ResumableDownloadRecord>()

    // --- Pure testable helpers ---

    internal fun sanitizeFileName(url: String, rawFileName: String?): String {
        val candidate = rawFileName?.trim().orEmpty().ifBlank {
            URLUtil.guessFileName(url, null, null)
        }
        val sanitized = candidate
            .replace(INVALID_FILENAME_CHARS_REGEX, "_")
            .trim()
            .trimStart('.')
            .take(180)
        return sanitized.ifBlank { "download_${System.currentTimeMillis()}" }
    }

    internal fun resolveMimeType(fileName: String, responseContentType: String?): String {
        val cleanHeader = responseContentType
            ?.substringBefore(";")
            ?.trim()
            ?.takeIf { it.contains("/") }
        if (cleanHeader != null && !cleanHeader.equals("application/octet-stream", ignoreCase = true)) {
            return cleanHeader
        }
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return cleanHeader ?: "application/octet-stream"
    }

    internal fun parseContentRangeTotal(header: String?): Long {
        val text = header?.trim().orEmpty()
        if (text.isEmpty()) return -1L
        val match = CONTENT_RANGE_TOTAL_REGEX.matchEntire(text)
            ?: CONTENT_RANGE_UNSAT_REGEX.matchEntire(text)
            ?: return -1L
        val totalToken = match.groupValues[1]
        return if (totalToken == "*") -1L else totalToken.toLongOrNull() ?: -1L
    }

    internal fun buildResumeHeaders(
        downloadedBytes: Long,
        etag: String,
        lastModified: String
    ): Map<String, String> {
        if (downloadedBytes <= 0L) return emptyMap()
        val headers = LinkedHashMap<String, String>()
        headers["Range"] = "bytes=$downloadedBytes-"
        val validator = etag.trim().ifBlank { lastModified.trim() }
        if (validator.isNotEmpty()) {
            headers["If-Range"] = validator
        }
        return headers
    }

    internal fun shouldTruncateBeforeWrite(responseCode: Int, downloadedBytes: Long): Boolean {
        return downloadedBytes > 0L && responseCode == 200
    }

    internal fun computeProgressPercent(downloaded: Long, total: Long, status: String): Int {
        if (status == ResumableDownloadRecord.STATUS_COMPLETED) return 100
        if (total <= 0L) return -1
        return ((downloaded.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
    }

    internal fun parseHeaders(headersJson: String?): Map<String, String> {
        val text = headersJson?.trim().orEmpty()
        if (text.isEmpty()) return emptyMap()
        return try {
            val obj = JSONObject(text)
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()?.trim().orEmpty()
                if (k.isNotEmpty()) {
                    val v = obj.optString(k, "")
                    if (v.isNotEmpty()) map[k] = v
                }
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    // --- Persistence & temp storage ---

    fun getTempDir(context: Context): File {
        val dir = File(context.filesDir, TEMP_DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getPartFile(context: Context, id: String, existingPath: String = ""): File {
        if (existingPath.isNotBlank()) return File(existingPath)
        val safeId = id.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(48)
        return File(getTempDir(context), "$safeId.part")
    }

    internal fun saveRecord(context: Context, record: ResumableDownloadRecord) {
        synchronized(lock) {
            activeCache[record.id] = record
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString("$KEY_PREFIX${record.id}", record.toJson().toString()).apply()
            trimOldRecordsLocked(context)
        }
    }

    internal fun loadRecord(context: Context, id: String): ResumableDownloadRecord? {
        val key = id.trim()
        if (key.isEmpty()) return null
        activeCache[key]?.let { return it }
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString("$KEY_PREFIX$key", null) ?: return null
        return ResumableDownloadRecord.fromJson(raw)?.also { activeCache[key] = it }
    }

    internal fun removeRecord(context: Context, id: String) {
        synchronized(lock) {
            activeCache.remove(id)
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().remove("$KEY_PREFIX$id").apply()
        }
    }

    fun listRecords(context: Context): List<ResumableDownloadRecord> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val map = LinkedHashMap<String, ResumableDownloadRecord>()
        for ((key, value) in prefs.all) {
            if (key.startsWith(KEY_PREFIX) && value is String) {
                ResumableDownloadRecord.fromJson(value)?.let { map[it.id] = it }
            }
        }
        return map.values.sortedByDescending { it.updatedAtMs }
    }

    private fun trimOldRecordsLocked(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val records = prefs.all.entries
            .filter { it.key.startsWith(KEY_PREFIX) && it.value is String }
            .mapNotNull { ResumableDownloadRecord.fromJson(it.value as String) }
            .sortedByDescending { it.updatedAtMs }
        if (records.size <= MAX_STORED_RECORDS) return
        val editor = prefs.edit()
        for (old in records.drop(MAX_STORED_RECORDS)) {
            if (old.status == ResumableDownloadRecord.STATUS_DOWNLOADING ||
                old.status == ResumableDownloadRecord.STATUS_PAUSED
            ) {
                continue
            }
            activeCache.remove(old.id)
            editor.remove("$KEY_PREFIX${old.id}")
            if (old.partPath.isNotBlank()) {
                runCatching { File(old.partPath).delete() }
            }
        }
        editor.apply()
    }

    // --- Public API for NativeJsBridge ---

    fun startDownload(
        context: Context,
        rawUrl: String,
        rawFileName: String? = null,
        headersJson: String? = null
    ): String {
        val url = rawUrl.trim()
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return JSONObject().apply {
                put("ok", false)
                put("error", "Only http:// and https:// URLs are supported")
            }.toString()
        }

        val id = "rdl_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        val fileName = sanitizeFileName(url, rawFileName)
        val partFile = getPartFile(context, id)

        val headers = parseHeaders(headersJson).toMutableMap()
        if (headers.keys.none { it.equals("Cookie", ignoreCase = true) }) {
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            if (!cookie.isNullOrBlank()) {
                headers["Cookie"] = cookie
            }
        }
        val finalHeadersJson = if (headers.isNotEmpty()) JSONObject(headers as Map<*, *>).toString() else ""

        val record = ResumableDownloadRecord(
            id = id,
            url = url,
            fileName = fileName,
            mimeType = resolveMimeType(fileName, null),
            headersJson = finalHeadersJson,
            partPath = partFile.absolutePath,
            downloadedBytes = 0L,
            totalBytes = -1L,
            status = ResumableDownloadRecord.STATUS_PENDING,
            updatedAtMs = System.currentTimeMillis()
        )
        saveRecord(context, record)

        return try {
            val intent = Intent(context, ResumableDownloadService::class.java).apply {
                action = ResumableDownloadService.ACTION_START_OR_RESUME
                putExtra(ResumableDownloadService.EXTRA_DOWNLOAD_ID, id)
            }
            ContextCompat.startForegroundService(context, intent)
            record.toPublicJson().apply { put("ok", true) }.toString()
        } catch (e: Exception) {
            Log.e(TAG, "Failed starting ResumableDownloadService for $id", e)
            val failed = record.copy(
                status = ResumableDownloadRecord.STATUS_FAILED,
                error = e.localizedMessage ?: "Failed to start download service",
                updatedAtMs = System.currentTimeMillis()
            )
            saveRecord(context, failed)
            failed.toPublicJson().toString()
        }
    }

    fun pauseDownload(context: Context, id: String): Boolean {
        val record = loadRecord(context, id) ?: return false
        if (record.status == ResumableDownloadRecord.STATUS_COMPLETED ||
            record.status == ResumableDownloadRecord.STATUS_CANCELLED
        ) {
            return false
        }
        return try {
            val intent = Intent(context, ResumableDownloadService::class.java).apply {
                action = ResumableDownloadService.ACTION_PAUSE
                putExtra(ResumableDownloadService.EXTRA_DOWNLOAD_ID, id)
            }
            context.startService(intent)
            true
        } catch (_: Exception) {
            saveRecord(
                context,
                record.copy(
                    status = ResumableDownloadRecord.STATUS_PAUSED,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            true
        }
    }

    fun resumeDownload(context: Context, id: String): Boolean {
        val record = loadRecord(context, id) ?: return false
        if (record.status == ResumableDownloadRecord.STATUS_COMPLETED ||
            record.status == ResumableDownloadRecord.STATUS_CANCELLED
        ) {
            return false
        }
        return try {
            val intent = Intent(context, ResumableDownloadService::class.java).apply {
                action = ResumableDownloadService.ACTION_START_OR_RESUME
                putExtra(ResumableDownloadService.EXTRA_DOWNLOAD_ID, id)
            }
            ContextCompat.startForegroundService(context, intent)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed resuming download $id", e)
            false
        }
    }

    fun cancelDownload(context: Context, id: String): Boolean {
        val record = loadRecord(context, id) ?: return false
        return try {
            val intent = Intent(context, ResumableDownloadService::class.java).apply {
                action = ResumableDownloadService.ACTION_CANCEL
                putExtra(ResumableDownloadService.EXTRA_DOWNLOAD_ID, id)
            }
            context.startService(intent)
            true
        } catch (_: Exception) {
            runCatching { getPartFile(context, record.id, record.partPath).delete() }
            saveRecord(
                context,
                record.copy(
                    status = ResumableDownloadRecord.STATUS_CANCELLED,
                    updatedAtMs = System.currentTimeMillis()
                )
            )
            true
        }
    }

    fun getStatusJson(context: Context, id: String): String {
        val record = loadRecord(context, id)
            ?: return JSONObject().apply {
                put("ok", false)
                put("id", id)
                put("status", "not_found")
            }.toString()
        return record.toPublicJson().toString()
    }

    fun listDownloadsJson(context: Context): String {
        val arr = JSONArray()
        for (rec in listRecords(context)) {
            arr.put(rec.toPublicJson())
        }
        return arr.toString()
    }

    /**
     * Moves a completed `.part` file into the public `Downloads` collection via `MediaStore`
     * (API 29+) or direct public `Downloads` directory copy (API 24–28).
     */
    internal fun publishPartToDownloads(
        context: Context,
        partFile: File,
        fileName: String,
        mimeType: String
    ): String {
        if (!partFile.exists()) throw IllegalStateException("Temp download file missing")

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri: Uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("MediaStore insert returned null")
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(partFile).use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Unable to open MediaStore output stream")

                val doneValues = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                runCatching { partFile.delete() }
                uri.toString()
            } catch (e: Exception) {
                runCatching { resolver.delete(uri, null, null) }
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!downloadsDir.exists()) downloadsDir.mkdirs()
            val targetFile = resolveUniqueFile(downloadsDir, fileName)
            FileInputStream(partFile).use { input ->
                FileOutputStream(targetFile).use { out ->
                    input.copyTo(out, bufferSize = 64 * 1024)
                }
            }
            runCatching { partFile.delete() }
            Uri.fromFile(targetFile).toString()
        }
    }

    private fun resolveUniqueFile(dir: File, rawName: String): File {
        val candidate = File(dir, rawName)
        if (!candidate.exists()) return candidate
        val dot = rawName.lastIndexOf('.')
        val base = if (dot > 0) rawName.substring(0, dot) else rawName
        val ext = if (dot > 0) rawName.substring(dot) else ""
        for (i in 1..999) {
            val numbered = File(dir, "$base ($i)$ext")
            if (!numbered.exists()) return numbered
        }
        return File(dir, "${base}_${System.currentTimeMillis()}$ext")
    }
}
