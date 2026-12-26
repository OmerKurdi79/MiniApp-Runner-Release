package com.example.runner

import android.content.Context
import android.net.Uri
import android.util.Log
import android.webkit.WebResourceResponse
import com.example.bridge.MiniAppWebScripts
import com.example.storage.MiniAppStorageManager
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.Locale

/**
 * Builds [WebResourceResponse] streams for local MiniApp files (with early storage/media shims
 * and HTTP byte-range support) and proxied YouTube embeds.
 */
object LocalWebResponseBuilder {
    private const val TAG = "LocalWebResponseBuilder"
    private val YOUTUBE_ID_REGEX = Regex("^[A-Za-z0-9_-]{11}$")

    fun buildLocalFileResponse(
        context: Context,
        file: File,
        realFileUrl: String,
        displayTitle: String,
        rangeHeader: String?
    ): WebResourceResponse? {
        val mimeType = VirtualOriginHelper.resolveMimeTypeForFile(file.name)
        val charset = VirtualOriginHelper.resolveCharsetForMime(mimeType)
        val lowerName = file.name.lowercase(Locale.US)

        if ((lowerName.endsWith(".html") || lowerName.endsWith(".htm")) && file.length() <= 15L * 1024L * 1024L) {
            return try {
                val html = file.readText(Charsets.UTF_8)
                val identity = MiniAppStorageManager.resolveIdentity(
                    context = context,
                    appPathOrUrl = realFileUrl,
                    displayTitle = displayTitle
                )
                val shimScript = MiniAppStorageManager.buildStorageShimScript(
                    context = context,
                    identity = identity
                )
                val combinedEarlyShim = shimScript + "\n" + MiniAppWebScripts.buildMediaSessionEarlyShimScript()
                val injectedHtml = MiniAppStorageManager.injectStorageShimIntoHtml(html, combinedEarlyShim)
                val bytes = injectedHtml.toByteArray(Charsets.UTF_8)
                val headers = mapOf(
                    "Access-Control-Allow-Origin" to "*",
                    "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
                    "Access-Control-Allow-Headers" to "*",
                    "Referrer-Policy" to "strict-origin-when-cross-origin",
                    "Cache-Control" to "no-store",
                    "Content-Length" to bytes.size.toString()
                )
                WebResourceResponse(
                    "text/html",
                    "UTF-8",
                    200,
                    "OK",
                    headers,
                    ByteArrayInputStream(bytes)
                )
            } catch (e: Exception) {
                Log.w(TAG, "Storage shim injection fallback for ${file.path}", e)
                null
            }
        }

        return try {
            val totalLength = file.length()
            if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=", ignoreCase = true) && totalLength > 0L) {
                val spec = rangeHeader.substringAfter("=").substringBefore(",").trim()
                val parts = spec.split("-", limit = 2)
                val rawStart = parts.getOrNull(0)?.trim().orEmpty()
                val rawEnd = parts.getOrNull(1)?.trim().orEmpty()
                val parsedRange: Pair<Long, Long>? = if (rawStart.isEmpty() && rawEnd.isNotEmpty()) {
                    // Suffix byte range: bytes=-N -> last N bytes
                    val suffixLen = rawEnd.toLongOrNull()
                    if (suffixLen != null && suffixLen > 0L) {
                        val s = (totalLength - suffixLen).coerceAtLeast(0L)
                        Pair(s, totalLength - 1L)
                    } else null
                } else {
                    val s = rawStart.toLongOrNull()
                    val e = if (rawEnd.isEmpty()) totalLength - 1L else rawEnd.toLongOrNull()?.coerceAtMost(totalLength - 1L)
                    if (s != null && e != null && s >= 0L) Pair(s, e) else null
                }
                if (parsedRange == null || parsedRange.first >= totalLength || parsedRange.first > parsedRange.second) {
                    val errHeaders = mapOf(
                        "Access-Control-Allow-Origin" to "*",
                        "Accept-Ranges" to "bytes",
                        "Content-Range" to "bytes */$totalLength",
                        "Cache-Control" to "no-store"
                    )
                    return WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        416,
                        "Range Not Satisfiable",
                        errHeaders,
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                val (start, end) = parsedRange
                val rangeLen = end - start + 1L
                val raf = RandomAccessFile(file, "r")
                try {
                    raf.seek(start)
                } catch (seekErr: Exception) {
                    try { raf.close() } catch (_: Exception) {}
                    throw seekErr
                }
                val boundedStream = object : InputStream() {
                    private var remaining = rangeLen
                    override fun read(): Int {
                        if (remaining <= 0L) return -1
                        val b = raf.read()
                        if (b != -1) remaining--
                        return b
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (remaining <= 0L) return -1
                        val toRead = minOf(len.toLong(), remaining).toInt()
                        val n = raf.read(b, off, toRead)
                        if (n > 0) remaining -= n
                        return n
                    }
                    override fun close() {
                        raf.close()
                    }
                }
                val headers = mapOf(
                    "Access-Control-Allow-Origin" to "*",
                    "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
                    "Access-Control-Allow-Headers" to "*",
                    "Accept-Ranges" to "bytes",
                    "Content-Range" to "bytes $start-$end/$totalLength",
                    "Content-Length" to rangeLen.toString(),
                    "Cache-Control" to "no-store"
                )
                return WebResourceResponse(
                    mimeType,
                    charset,
                    206,
                    "Partial Content",
                    headers,
                    boundedStream
                )
            }

            val headers = mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
                "Access-Control-Allow-Headers" to "*",
                "Accept-Ranges" to "bytes",
                "Content-Length" to totalLength.toString(),
                "Cache-Control" to "no-store"
            )
            WebResourceResponse(
                mimeType,
                charset,
                200,
                "OK",
                headers,
                BufferedInputStream(FileInputStream(file), 64 * 1024)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed building local response for ${file.path}", e)
            null
        }
    }

    fun buildYouTubeEmbedResponse(uri: Uri): WebResourceResponse {
        val vid = uri.getQueryParameter("v")?.trim().orEmpty()
        if (!YOUTUBE_ID_REGEX.matches(vid)) {
            val err = "Invalid YouTube video ID".toByteArray(Charsets.UTF_8)
            return WebResourceResponse(
                "text/plain",
                "UTF-8",
                400,
                "Bad Request",
                mapOf("Cache-Control" to "no-store"),
                ByteArrayInputStream(err)
            )
        }
        val autoplay = if (uri.getQueryParameter("autoplay") == "1") "1" else "0"
        val mute = if (uri.getQueryParameter("mute") == "1") "1" else "0"
        val controls = if (uri.getQueryParameter("controls") == "0") "0" else "1"
        val rel = if (uri.getQueryParameter("rel") == "1") "1" else "0"
        val startSec = uri.getQueryParameter("start")?.toIntOrNull()?.coerceAtLeast(0)
        val useNoCookie = uri.getQueryParameter("nocookie") != "0"
        val ytHost = if (useNoCookie) "www.youtube-nocookie.com" else "www.youtube.com"
        val params = buildString {
            append("autoplay=").append(autoplay)
            append("&mute=").append(mute)
            append("&controls=").append(controls)
            append("&rel=").append(rel)
            append("&playsinline=1&modestbranding=1&enablejsapi=1")
            append("&origin=").append(Uri.encode(VirtualOriginHelper.YOUTUBE_EMBED_ORIGIN))
            if (startSec != null && startSec > 0) {
                append("&start=").append(startSec)
            }
        }
        val embedSrc = "https://$ytHost/embed/$vid?$params"
        val html = """
            <!doctype html>
            <html>
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
              <meta name="referrer" content="strict-origin-when-cross-origin">
              <style>
                html,body{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden;}
                iframe{position:fixed;inset:0;width:100%;height:100%;border:0;}
              </style>
            </head>
            <body>
              <iframe src="$embedSrc"
                referrerpolicy="strict-origin-when-cross-origin"
                allow="accelerometer; autoplay; clipboard-write; encrypted-media; gyroscope; picture-in-picture; web-share; fullscreen"
                allowfullscreen></iframe>
            </body>
            </html>
        """.trimIndent()
        val bytes = html.toByteArray(Charsets.UTF_8)
        return WebResourceResponse(
            "text/html",
            "UTF-8",
            200,
            "OK",
            mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Referrer-Policy" to "strict-origin-when-cross-origin",
                "Cache-Control" to "no-store",
                "Content-Length" to bytes.size.toString()
            ),
            ByteArrayInputStream(bytes)
        )
    }
}
