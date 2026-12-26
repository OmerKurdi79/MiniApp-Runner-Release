package com.example.download

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.widget.Toast
import com.example.R
import org.json.JSONObject

/**
 * Isolated native Android DownloadManager helper for MiniApp Runner.
 * Enqueues background system downloads directly into Downloads with notification progress,
 * optional custom HTTP headers (Referer, User-Agent, Cookie, Authorization), and status queries.
 */
object NativeDownloadHelper {
    private const val TAG = "NativeDownloadHelper"

    fun enqueueDownload(
        context: Context,
        rawUrl: String,
        rawFileName: String? = null,
        headersJson: String? = null,
        showToast: Boolean = true
    ): String {
        val url = rawUrl.trim()
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return JSONObject().apply {
                put("ok", false)
                put("downloadId", -1L)
                put("error", "Only http:// and https:// URLs are supported by DownloadManager")
            }.toString()
        }

        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: return JSONObject().apply {
                put("ok", false)
                put("downloadId", -1L)
                put("error", "DownloadManager system service unavailable")
            }.toString()

        return try {
            val fileName = resolveFileName(url, rawFileName)
            val request = DownloadManager.Request(Uri.parse(url))
                .setTitle(fileName)
                .setDescription(context.getString(R.string.download_description))
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, fileName)

            val headers = parseHeaders(headersJson)
            var hasCookieHeader = false
            headers.forEach { (key, value) ->
                if (key.equals("Cookie", ignoreCase = true)) {
                    hasCookieHeader = true
                }
                request.addRequestHeader(key, value)
            }

            if (!hasCookieHeader) {
                val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
                if (!cookie.isNullOrBlank()) {
                    request.addRequestHeader("Cookie", cookie)
                }
            }

            val downloadId = dm.enqueue(request)

            if (showToast) {
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        context.applicationContext,
                        context.getString(R.string.download_started_toast, fileName),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            JSONObject().apply {
                put("ok", true)
                put("downloadId", downloadId)
                put("fileName", fileName)
                put("directory", Environment.DIRECTORY_DOWNLOADS)
            }.toString()
        } catch (e: Exception) {
            Log.e(TAG, "enqueueDownload failed for $url", e)
            JSONObject().apply {
                put("ok", false)
                put("downloadId", -1L)
                put("error", e.localizedMessage ?: "Download failed to start")
            }.toString()
        }
    }

    fun getDownloadStatusJson(context: Context, downloadId: Long): String {
        if (downloadId < 0L) {
            return JSONObject().apply {
                put("ok", false)
                put("status", "invalid")
                put("error", "Invalid downloadId")
            }.toString()
        }
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: return JSONObject().apply {
                put("ok", false)
                put("status", "unavailable")
            }.toString()

        return try {
            val query = DownloadManager.Query().setFilterById(downloadId)
            dm.query(query)?.use { cursor ->
                if (!cursor.moveToFirst()) {
                    return JSONObject().apply {
                        put("ok", false)
                        put("downloadId", downloadId)
                        put("status", "not_found")
                    }.toString()
                }

                val statusInt = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val downloaded = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                val localUri = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)).orEmpty()
                val title = cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)).orEmpty()
                val reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))

                val statusLabel = when (statusInt) {
                    DownloadManager.STATUS_PENDING -> "pending"
                    DownloadManager.STATUS_RUNNING -> "running"
                    DownloadManager.STATUS_PAUSED -> "paused"
                    DownloadManager.STATUS_SUCCESSFUL -> "successful"
                    DownloadManager.STATUS_FAILED -> "failed"
                    else -> "unknown"
                }

                val progress = if (total > 0L) {
                    ((downloaded.toDouble() / total.toDouble()) * 100.0).toInt().coerceIn(0, 100)
                } else if (statusInt == DownloadManager.STATUS_SUCCESSFUL) {
                    100
                } else {
                    -1
                }

                JSONObject().apply {
                    put("ok", true)
                    put("downloadId", downloadId)
                    put("status", statusLabel)
                    put("bytesDownloaded", downloaded)
                    put("totalBytes", total)
                    put("progress", progress)
                    put("localUri", localUri)
                    put("title", title)
                    put("reason", reason)
                }.toString()
            } ?: JSONObject().apply {
                put("ok", false)
                put("downloadId", downloadId)
                put("status", "not_found")
            }.toString()
        } catch (e: Exception) {
            Log.w(TAG, "getDownloadStatusJson failed for $downloadId", e)
            JSONObject().apply {
                put("ok", false)
                put("downloadId", downloadId)
                put("status", "error")
                put("error", e.localizedMessage ?: "Query failed")
            }.toString()
        }
    }

    fun cancelDownload(context: Context, downloadId: Long): Boolean {
        if (downloadId < 0L) return false
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager ?: return false
        return try {
            dm.remove(downloadId) > 0
        } catch (_: Exception) {
            false
        }
    }

    private val INVALID_FILENAME_CHARS_REGEX = Regex("[\\\\/:*?\"<>|\\r\\n]")

    private fun resolveFileName(url: String, rawFileName: String?): String {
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

    private fun parseHeaders(headersJson: String?): Map<String, String> {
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
}
