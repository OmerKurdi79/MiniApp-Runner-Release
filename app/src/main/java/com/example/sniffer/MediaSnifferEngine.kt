package com.example.sniffer

import android.net.Uri
import android.util.Log
import android.webkit.CookieManager
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Pure, modular network request and response-header classifier for the native Sniffer Browser.
 * Detects downloadable video/audio/streaming/file URLs without blocking WebView playback,
 * and supports lightweight non-blocking HEAD/Range metadata probes via OkHttp.
 */
object MediaSnifferEngine {
    private const val TAG = "MediaSnifferEngine"

    sealed class InspectionResult {
        data class Detected(
            val item: SniffedMediaItem,
            val shouldProbeMetadata: Boolean
        ) : InspectionResult()

        data class ProbeCandidate(
            val url: String,
            val referer: String,
            val userAgent: String,
            val cookie: String,
            val pageUrl: String,
            val pageTitle: String
        ) : InspectionResult()

        data object Ignored : InspectionResult()
    }

    private val STREAM_EXTENSIONS = setOf("m3u8", "mpd", "f4m")
    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "flv", "3gp", "wmv", "ogv", "m2ts", "ts"
    )
    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "weba"
    )
    private val FILE_EXTENSIONS = setOf(
        "apk", "apks", "xapk", "zip", "rar", "7z", "tar", "gz", "tgz", "xz", "bz2",
        "iso", "pdf", "epub", "torrent", "exe", "dmg", "deb", "msi"
    )

    private val IGNORED_EXTENSIONS = setOf(
        "js", "mjs", "cjs", "css", "html", "htm", "xhtml", "php", "asp", "aspx", "jsp",
        "png", "jpg", "jpeg", "gif", "webp", "svg", "ico", "bmp", "avif",
        "woff", "woff2", "ttf", "otf", "eot",
        "json", "map", "vtt", "srt", "ass", "txt", "css",
        // Segmented DASH/HLS fragment formats (parent .m3u8 / .mpd playlist is captured instead)
        "m4s", "cmfv", "cmfa", "cmft", "fmp4"
    )

    private val SEGMENT_TS_PATTERN = Regex(
        "(?:^|[_\\-/])(?:seg(?:ment)?|chunk|frag(?:ment)?|part|media|hls|vid|aud|stream|index|file|seq|s)?[_\\-]?\\d{1,7}\\.ts$",
        RegexOption.IGNORE_CASE
    )
    private val CD_EXT_FILENAME_REGEX = Regex("filename\\*\\s*=\\s*(?:UTF-8|utf-8)?''([^;\\r\\n]+)", RegexOption.IGNORE_CASE)
    private val CD_QUOTED_FILENAME_REGEX = Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
    private val CD_PLAIN_FILENAME_REGEX = Regex("filename\\s*=\\s*([^;\\r\\n]+)", RegexOption.IGNORE_CASE)
    private val QUERY_MIME_REGEX = Regex("[?&](?:mime|content-type)=([^&]+)", RegexOption.IGNORE_CASE)
    private val ILLEGAL_FILENAME_CHARS_REGEX = Regex("[\\\\/:*?\"<>|\\r\\n\\t]+")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val FILENAME_QUERY_CANDIDATES = arrayOf("filename", "file", "name", "download", "title", "response-content-disposition")
    private val EXT_QUERY_CANDIDATES = arrayOf("filename", "file", "name", "response-content-disposition")
    private val HEAD_FALLBACK_STATUS_CODES = setOf(403, 405, 501)

    private val GENERIC_FILENAMES = setOf(
        "master", "index", "playlist", "manifest", "videoplayback", "stream", "media",
        "video", "audio", "play", "watch", "file", "download", "chunklist", "prog_index"
    )

    private val EXT_TO_MIME = mapOf(
        "mp4" to "video/mp4",
        "m4v" to "video/x-m4v",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "mov" to "video/quicktime",
        "avi" to "video/x-msvideo",
        "flv" to "video/x-flv",
        "3gp" to "video/3gpp",
        "wmv" to "video/x-ms-wmv",
        "ogv" to "video/ogg",
        "ts" to "video/mp2t",
        "m2ts" to "video/mp2t",
        "m3u8" to "application/vnd.apple.mpegurl",
        "mpd" to "application/dash+xml",
        "f4m" to "application/f4m+xml",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "flac" to "audio/flac",
        "ogg" to "audio/ogg",
        "opus" to "audio/opus",
        "wav" to "audio/wav",
        "wma" to "audio/x-ms-wma",
        "weba" to "audio/webm",
        "apk" to "application/vnd.android.package-archive",
        "apks" to "application/octet-stream",
        "xapk" to "application/octet-stream",
        "zip" to "application/zip",
        "rar" to "application/vnd.rar",
        "7z" to "application/x-7z-compressed",
        "tar" to "application/x-tar",
        "gz" to "application/gzip",
        "tgz" to "application/gzip",
        "xz" to "application/x-xz",
        "bz2" to "application/x-bzip2",
        "iso" to "application/x-iso9660-image",
        "pdf" to "application/pdf",
        "epub" to "application/epub+zip",
        "torrent" to "application/x-bittorrent",
        "exe" to "application/vnd.microsoft.portable-executable",
        "dmg" to "application/x-apple-diskimage",
        "deb" to "application/vnd.debian.binary-package",
        "msi" to "application/x-msi"
    )

    private val MIME_TO_EXT = mapOf(
        "video/mp4" to "mp4",
        "video/x-m4v" to "m4v",
        "video/x-matroska" to "mkv",
        "video/webm" to "webm",
        "video/quicktime" to "mov",
        "video/x-msvideo" to "avi",
        "video/x-flv" to "flv",
        "video/3gpp" to "3gp",
        "video/ogg" to "ogv",
        "video/mp2t" to "ts",
        "application/vnd.apple.mpegurl" to "m3u8",
        "application/x-mpegurl" to "m3u8",
        "audio/mpegurl" to "m3u8",
        "audio/x-mpegurl" to "m3u8",
        "application/dash+xml" to "mpd",
        "audio/mpeg" to "mp3",
        "audio/mp3" to "mp3",
        "audio/mp4" to "m4a",
        "audio/x-m4a" to "m4a",
        "audio/aac" to "aac",
        "audio/flac" to "flac",
        "audio/ogg" to "ogg",
        "audio/opus" to "opus",
        "audio/wav" to "wav",
        "audio/webm" to "weba",
        "application/vnd.android.package-archive" to "apk",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/vnd.rar" to "rar",
        "application/x-rar-compressed" to "rar",
        "application/x-7z-compressed" to "7z",
        "application/pdf" to "pdf",
        "application/epub+zip" to "epub",
        "application/x-bittorrent" to "torrent"
    )

    private val probeHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    fun getCookieForUrl(url: String): String {
        return try {
            CookieManager.getInstance().getCookie(url).orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun normalizeItemKey(url: String): String {
        val trimmed = url.trim()
        val beforeHash = trimmed.substringBefore("#")
        return beforeHash
    }

    fun inspectRequest(
        url: String,
        method: String?,
        requestHeaders: Map<String, String>?,
        isForMainFrame: Boolean,
        pageUrl: String,
        pageTitle: String,
        fallbackUserAgent: String,
        cookie: String
    ): InspectionResult {
        val trimmedUrl = url.trim()
        val lowerUrl = trimmedUrl.lowercase(Locale.US)
        if (!lowerUrl.startsWith("http://") && !lowerUrl.startsWith("https://")) {
            return InspectionResult.Ignored
        }
        if (!method.isNullOrBlank() && !method.equals("GET", ignoreCase = true) && !method.equals("HEAD", ignoreCase = true)) {
            return InspectionResult.Ignored
        }

        val headers = requestHeaders.orEmpty()
        val referer = findHeader(headers, "Referer").ifBlank { pageUrl }
        val userAgent = findHeader(headers, "User-Agent").ifBlank { fallbackUserAgent }
        val resolvedCookie = cookie.ifBlank { findHeader(headers, "Cookie") }
        val accept = findHeader(headers, "Accept").lowercase(Locale.US)
        val range = findHeader(headers, "Range")

        val parsedUri = safeParseUri(trimmedUrl)
        val path = parsedUri?.path.orEmpty()
        val lowerPath = path.lowercase(Locale.US)
        val pathExt = extractExtensionFromPath(lowerPath)

        // Ignore obvious non-media static assets immediately
        if (pathExt in IGNORED_EXTENSIONS) {
            return InspectionResult.Ignored
        }

        // Filter out TypeScript source files & numbered HLS .ts chunk spam
        if (pathExt == "ts") {
            val isScriptRequest = accept.contains("javascript") || accept.contains("text/")
            val looksLikeSource = lowerPath.contains("/src/") || lowerPath.contains("/node_modules/")
            val looksLikeHlsSegment = SEGMENT_TS_PATTERN.containsMatchIn(lowerPath)
            if (isScriptRequest || looksLikeSource || looksLikeHlsSegment) {
                return InspectionResult.Ignored
            }
        }

        // 1. Direct path extension match
        val categoryFromExt = classifyExtension(pathExt)
        if (categoryFromExt != null) {
            val mime = EXT_TO_MIME[pathExt] ?: defaultMimeForCategory(categoryFromExt)
            val fileName = extractFileName(
                url = trimmedUrl,
                contentDisposition = null,
                mimeType = mime,
                pageTitle = pageTitle
            )
            val item = SniffedMediaItem(
                id = normalizeItemKey(trimmedUrl),
                url = trimmedUrl,
                mimeType = mime,
                fileName = fileName,
                referer = referer,
                userAgent = userAgent,
                cookie = resolvedCookie,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                sizeBytes = -1L,
                category = categoryFromExt,
                source = "sniffer"
            )
            // Probe direct downloadable video/audio/files to enrich exact size & Content-Disposition
            val shouldProbe = categoryFromExt != SniffedMediaCategory.STREAM
            return InspectionResult.Detected(item, shouldProbeMetadata = shouldProbe)
        }

        // 2. SmoothStreaming / ISM manifest or explicit HLS/DASH path patterns
        if (lowerPath.endsWith("/manifest") && lowerPath.contains(".ism")) {
            val item = SniffedMediaItem(
                id = normalizeItemKey(trimmedUrl),
                url = trimmedUrl,
                mimeType = "application/vnd.ms-sstr+xml",
                fileName = extractFileName(trimmedUrl, null, "application/vnd.apple.mpegurl", pageTitle),
                referer = referer,
                userAgent = userAgent,
                cookie = resolvedCookie,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                category = SniffedMediaCategory.STREAM,
                source = "sniffer"
            )
            return InspectionResult.Detected(item, shouldProbeMetadata = false)
        }

        // 3. Query string MIME or filename hints (e.g. videoplayback?mime=video/mp4 or response-content-disposition)
        val queryMimeHint = extractQueryMimeHint(parsedUri, lowerUrl)
        if (queryMimeHint != null) {
            val cat = classifyMimeType(queryMimeHint)
            if (cat != null) {
                val fileName = extractFileName(trimmedUrl, null, queryMimeHint, pageTitle)
                val item = SniffedMediaItem(
                    id = normalizeItemKey(trimmedUrl),
                    url = trimmedUrl,
                    mimeType = queryMimeHint,
                    fileName = fileName,
                    referer = referer,
                    userAgent = userAgent,
                    cookie = resolvedCookie,
                    pageUrl = pageUrl,
                    pageTitle = pageTitle,
                    category = cat,
                    source = "sniffer"
                )
                return InspectionResult.Detected(item, shouldProbeMetadata = cat != SniffedMediaCategory.STREAM)
            }
        }

        val queryFileExt = extractExtensionFromQuery(parsedUri)
        val queryExtCategory = classifyExtension(queryFileExt)
        if (queryExtCategory != null) {
            val mime = EXT_TO_MIME[queryFileExt] ?: defaultMimeForCategory(queryExtCategory)
            val fileName = extractFileName(trimmedUrl, null, mime, pageTitle)
            val item = SniffedMediaItem(
                id = normalizeItemKey(trimmedUrl),
                url = trimmedUrl,
                mimeType = mime,
                fileName = fileName,
                referer = referer,
                userAgent = userAgent,
                cookie = resolvedCookie,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                category = queryExtCategory,
                source = "sniffer"
            )
            return InspectionResult.Detected(item, shouldProbeMetadata = queryExtCategory != SniffedMediaCategory.STREAM)
        }

        // 4. Request Accept header explicitly requesting video/* or audio/*
        if (!isForMainFrame && (accept.startsWith("video/") || accept.startsWith("audio/"))) {
            val primaryAccept = accept.substringBefore(",").substringBefore(";").trim()
            val cat = if (primaryAccept.startsWith("audio/")) SniffedMediaCategory.AUDIO else SniffedMediaCategory.VIDEO
            val mime = if (primaryAccept.endsWith("/*")) defaultMimeForCategory(cat) else primaryAccept
            val item = SniffedMediaItem(
                id = normalizeItemKey(trimmedUrl),
                url = trimmedUrl,
                mimeType = mime,
                fileName = extractFileName(trimmedUrl, null, mime, pageTitle),
                referer = referer,
                userAgent = userAgent,
                cookie = resolvedCookie,
                pageUrl = pageUrl,
                pageTitle = pageTitle,
                category = cat,
                source = "sniffer"
            )
            return InspectionResult.Detected(item, shouldProbeMetadata = true)
        }

        // 5. Range header on extensionless subresource (common for <video>/<audio> streaming CDNs)
        if (!isForMainFrame && range.startsWith("bytes=", ignoreCase = true) && pathExt.isEmpty()) {
            return InspectionResult.ProbeCandidate(
                url = trimmedUrl,
                referer = referer,
                userAgent = userAgent,
                cookie = resolvedCookie,
                pageUrl = pageUrl,
                pageTitle = pageTitle
            )
        }

        // 6. Common streaming keyword endpoints without extension (e.g. /hls/.../playlist, /dash/..., /videoplayback)
        if (!isForMainFrame && pathExt.isEmpty() && (
                lowerPath.contains("/videoplayback") ||
                lowerPath.endsWith("/m3u8") ||
                lowerPath.endsWith("/mpd") ||
                lowerUrl.contains("format=m3u8") ||
                lowerUrl.contains("format=mpd")
            )
        ) {
            return InspectionResult.ProbeCandidate(
                url = trimmedUrl,
                referer = referer,
                userAgent = userAgent,
                cookie = resolvedCookie,
                pageUrl = pageUrl,
                pageTitle = pageTitle
            )
        }

        return InspectionResult.Ignored
    }

    /**
     * Classifies an HTTP response based on real Content-Type / Content-Disposition / Content-Length headers.
     */
    fun classifyResponseHeaders(
        url: String,
        contentType: String?,
        contentDisposition: String?,
        contentLength: Long,
        referer: String,
        userAgent: String,
        cookie: String,
        pageUrl: String,
        pageTitle: String,
        source: String = "sniffer"
    ): SniffedMediaItem? {
        val cleanMime = contentType
            ?.substringBefore(";")
            ?.trim()
            ?.lowercase(Locale.US)
            .orEmpty()

        val dispositionName = parseContentDispositionFilename(contentDisposition)
        val dispExt = dispositionName?.let { extractExtensionFromPath(it.lowercase(Locale.US)) }.orEmpty()
        val urlExt = extractExtensionFromPath(safeParseUri(url)?.path.orEmpty().lowercase(Locale.US))

        // Ignore HTML/text/image/font responses even if Range header was sent
        if (cleanMime.startsWith("text/") && cleanMime != "text/vtt" && !cleanMime.contains("mpegurl")) {
            if (dispositionName.isNullOrBlank()) return null
        }
        if (cleanMime.startsWith("image/") || cleanMime.startsWith("font/") || cleanMime == "application/json" || cleanMime == "application/javascript") {
            return null
        }

        var category = classifyMimeType(cleanMime)
        if (category == null && dispExt.isNotEmpty()) {
            category = classifyExtension(dispExt)
        }
        if (category == null && urlExt.isNotEmpty()) {
            category = classifyExtension(urlExt)
        }
        if (category == null) {
            val isAttachment = contentDisposition?.contains("attachment", ignoreCase = true) == true
            val isOctetStream = cleanMime == "application/octet-stream" || cleanMime == "binary/octet-stream"
            if (isAttachment || (isOctetStream && (contentLength >= 256L * 1024L || !dispositionName.isNullOrBlank()))) {
                category = SniffedMediaCategory.FILE
            }
        }
        if (category == null) return null

        val resolvedMime = when {
            cleanMime.isNotBlank() && cleanMime != "application/octet-stream" -> cleanMime
            dispExt.isNotEmpty() && EXT_TO_MIME[dispExt] != null -> EXT_TO_MIME[dispExt]!!
            urlExt.isNotEmpty() && EXT_TO_MIME[urlExt] != null -> EXT_TO_MIME[urlExt]!!
            cleanMime.isNotBlank() -> cleanMime
            else -> defaultMimeForCategory(category)
        }

        val fileName = extractFileName(
            url = url,
            contentDisposition = contentDisposition,
            mimeType = resolvedMime,
            pageTitle = pageTitle
        )

        return SniffedMediaItem(
            id = normalizeItemKey(url),
            url = url,
            mimeType = resolvedMime,
            fileName = fileName,
            referer = referer,
            userAgent = userAgent,
            cookie = cookie,
            pageUrl = pageUrl,
            pageTitle = pageTitle,
            sizeBytes = contentLength,
            category = category,
            source = source
        )
    }

    /**
     * Builds a [SniffedMediaItem] from WebView's DownloadListener callback.
     */
    fun fromDownloadListener(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?,
        contentLength: Long,
        referer: String,
        cookie: String,
        pageUrl: String,
        pageTitle: String
    ): SniffedMediaItem {
        val cleanMime = mimeType?.substringBefore(";")?.trim()?.lowercase(Locale.US).orEmpty()
        val fileName = extractFileName(
            url = url,
            contentDisposition = contentDisposition,
            mimeType = cleanMime.ifBlank { null },
            pageTitle = pageTitle
        )
        val ext = extractExtensionFromPath(fileName.lowercase(Locale.US))
        val resolvedMime = when {
            cleanMime.isNotBlank() && cleanMime != "application/octet-stream" -> cleanMime
            ext.isNotEmpty() && EXT_TO_MIME[ext] != null -> EXT_TO_MIME[ext]!!
            cleanMime.isNotBlank() -> cleanMime
            else -> "application/octet-stream"
        }
        val category = classifyMimeType(resolvedMime)
            ?: classifyExtension(ext)
            ?: SniffedMediaCategory.FILE

        return SniffedMediaItem(
            id = normalizeItemKey(url),
            url = url,
            mimeType = resolvedMime,
            fileName = fileName,
            referer = referer,
            userAgent = userAgent.orEmpty(),
            cookie = cookie,
            pageUrl = pageUrl,
            pageTitle = pageTitle,
            sizeBytes = contentLength,
            category = category,
            source = "download_listener"
        )
    }

    /**
     * Non-blocking metadata probe (called on Dispatchers.IO). Sends HEAD first and falls back to
     * a 1-byte Range GET if the server rejects HEAD. Never buffers the response body.
     */
    fun probeUrlMetadata(
        url: String,
        referer: String,
        userAgent: String,
        cookie: String,
        pageUrl: String,
        pageTitle: String
    ): SniffedMediaItem? {
        val headersBuilder = { builder: Request.Builder ->
            if (userAgent.isNotBlank()) builder.header("User-Agent", userAgent)
            if (referer.isNotBlank()) builder.header("Referer", referer)
            if (cookie.isNotBlank()) builder.header("Cookie", cookie)
            builder
        }

        // Try HEAD first
        try {
            val headReq = headersBuilder(Request.Builder().url(url).head()).build()
            probeHttpClient.newCall(headReq).execute().use { resp ->
                if (resp.isSuccessful) {
                    val ct = resp.header("Content-Type")
                    val cd = resp.header("Content-Disposition")
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    return classifyResponseHeaders(
                        url = url,
                        contentType = ct,
                        contentDisposition = cd,
                        contentLength = len,
                        referer = referer,
                        userAgent = userAgent,
                        cookie = cookie,
                        pageUrl = pageUrl,
                        pageTitle = pageTitle
                    )
                }
                if (resp.code !in HEAD_FALLBACK_STATUS_CODES) {
                    return null
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "HEAD probe skipped for $url: ${e.message}")
        }

        // Fallback: 1-byte Range GET
        return try {
            val rangeReq = headersBuilder(
                Request.Builder()
                    .url(url)
                    .get()
                    .header("Range", "bytes=0-0")
            ).build()
            probeHttpClient.newCall(rangeReq).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 206) return null
                val ct = resp.header("Content-Type")
                val cd = resp.header("Content-Disposition")
                val contentRange = resp.header("Content-Range")
                val totalFromRange = contentRange
                    ?.substringAfter("/", "")
                    ?.trim()
                    ?.takeIf { it != "*" }
                    ?.toLongOrNull()
                val len = totalFromRange
                    ?: resp.header("Content-Length")?.toLongOrNull()?.takeIf { resp.code == 200 }
                    ?: -1L
                classifyResponseHeaders(
                    url = url,
                    contentType = ct,
                    contentDisposition = cd,
                    contentLength = len,
                    referer = referer,
                    userAgent = userAgent,
                    cookie = cookie,
                    pageUrl = pageUrl,
                    pageTitle = pageTitle
                )
            }
        } catch (e: Exception) {
            Log.d(TAG, "Range probe failed for $url: ${e.message}")
            null
        }
    }

    fun classifyExtension(ext: String): SniffedMediaCategory? {
        if (ext.isBlank()) return null
        return when (ext.lowercase(Locale.US)) {
            in STREAM_EXTENSIONS -> SniffedMediaCategory.STREAM
            in VIDEO_EXTENSIONS -> SniffedMediaCategory.VIDEO
            in AUDIO_EXTENSIONS -> SniffedMediaCategory.AUDIO
            in FILE_EXTENSIONS -> SniffedMediaCategory.FILE
            else -> null
        }
    }

    fun classifyMimeType(mimeType: String?): SniffedMediaCategory? {
        val m = mimeType?.substringBefore(";")?.trim()?.lowercase(Locale.US).orEmpty()
        if (m.isBlank()) return null
        return when {
            m == "application/vnd.apple.mpegurl" ||
                m == "application/x-mpegurl" ||
                m == "audio/mpegurl" ||
                m == "audio/x-mpegurl" ||
                m == "application/dash+xml" ||
                m == "application/f4m+xml" ||
                m == "application/vnd.ms-sstr+xml" -> SniffedMediaCategory.STREAM
            m.startsWith("video/") -> SniffedMediaCategory.VIDEO
            m.startsWith("audio/") -> SniffedMediaCategory.AUDIO
            m == "application/vnd.android.package-archive" ||
                m == "application/zip" ||
                m == "application/x-zip-compressed" ||
                m == "application/vnd.rar" ||
                m == "application/x-rar-compressed" ||
                m == "application/x-7z-compressed" ||
                m == "application/gzip" ||
                m == "application/x-tar" ||
                m == "application/x-iso9660-image" ||
                m == "application/pdf" ||
                m == "application/epub+zip" ||
                m == "application/x-bittorrent" -> SniffedMediaCategory.FILE
            else -> null
        }
    }

    fun parseContentDispositionFilename(contentDisposition: String?): String? {
        if (contentDisposition.isNullOrBlank()) return null

        // RFC 5987: filename*=UTF-8''encoded%20name.mp4
        val extMatch = CD_EXT_FILENAME_REGEX.find(contentDisposition)
        if (extMatch != null) {
            val raw = extMatch.groupValues[1].trim().trim('"', '\'')
            val decoded = safeUrlDecode(raw)
            if (decoded.isNotBlank()) return sanitizeFileName(decoded)
        }

        // Standard: filename="example.mp4" or filename=example.mp4
        val quotedMatch = CD_QUOTED_FILENAME_REGEX.find(contentDisposition)
        if (quotedMatch != null) {
            val cleaned = sanitizeFileName(quotedMatch.groupValues[1].trim())
            if (cleaned.isNotBlank()) return cleaned
        }

        val plainMatch = CD_PLAIN_FILENAME_REGEX.find(contentDisposition)
        if (plainMatch != null) {
            val cleaned = sanitizeFileName(plainMatch.groupValues[1].trim().trim('"', '\''))
            if (cleaned.isNotBlank()) return cleaned
        }

        return null
    }

    fun extractFileName(
        url: String,
        contentDisposition: String?,
        mimeType: String?,
        pageTitle: String? = null
    ): String {
        val fromDisposition = parseContentDispositionFilename(contentDisposition)
        if (!fromDisposition.isNullOrBlank()) {
            return ensureExtension(fromDisposition, mimeType)
        }

        val parsedUri = safeParseUri(url)
        // Check query parameters that commonly hold filenames
        for (param in FILENAME_QUERY_CANDIDATES) {
            val v = safeQueryParam(parsedUri, param)
            if (!v.isNullOrBlank()) {
                val parsed = if (param == "response-content-disposition") {
                    parseContentDispositionFilename(v)
                } else {
                    sanitizeFileName(v.substringAfterLast('/'))
                }
                if (!parsed.isNullOrBlank() && parsed.length >= 2) {
                    return ensureExtension(parsed, mimeType)
                }
            }
        }

        val rawSegment = parsedUri?.lastPathSegment
            ?.let { safeUrlDecode(it) }
            ?.let { sanitizeFileName(it) }
            .orEmpty()

        val extFromSegment = extractExtensionFromPath(rawSegment.lowercase(Locale.US))
        val baseFromSegment = if (extFromSegment.isNotEmpty()) {
            rawSegment.substringBeforeLast('.')
        } else {
            rawSegment
        }

        val isGenericName = baseFromSegment.isBlank() ||
            baseFromSegment.lowercase(Locale.US) in GENERIC_FILENAMES ||
            baseFromSegment.length <= 2 ||
            baseFromSegment.all { it.isDigit() }

        val cleanPageTitle = pageTitle
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.startsWith("http://", true) && !it.startsWith("https://", true) }
            ?.let { sanitizeFileName(it).take(72).trim() }

        val chosenBase = if (isGenericName && !cleanPageTitle.isNullOrBlank()) {
            val resolvedExt = extFromSegment.ifBlank { extensionForMime(mimeType) }
            if (resolvedExt.isNotBlank()) "$cleanPageTitle.$resolvedExt" else cleanPageTitle
        } else if (rawSegment.isNotBlank()) {
            ensureExtension(rawSegment, mimeType)
        } else if (!cleanPageTitle.isNullOrBlank()) {
            ensureExtension(cleanPageTitle, mimeType)
        } else {
            ensureExtension("media_${System.currentTimeMillis() % 100000}", mimeType)
        }

        return chosenBase
    }

    private fun ensureExtension(name: String, mimeType: String?): String {
        val currentExt = extractExtensionFromPath(name.lowercase(Locale.US))
        if (currentExt.isNotEmpty() && currentExt.length in 1..6) {
            return name
        }
        val inferred = extensionForMime(mimeType)
        return if (inferred.isNotBlank()) "$name.$inferred" else name
    }

    private fun extensionForMime(mimeType: String?): String {
        val clean = mimeType?.substringBefore(";")?.trim()?.lowercase(Locale.US).orEmpty()
        return MIME_TO_EXT[clean] ?: ""
    }

    private fun extractExtensionFromPath(lowerPath: String): String {
        if (lowerPath.isBlank()) return ""
        val lastSeg = lowerPath.substringAfterLast('/')
        if (!lastSeg.contains('.')) return ""
        val ext = lastSeg.substringAfterLast('.')
        return if (ext.length in 1..6 && ext.all { it.isLetterOrDigit() }) ext else ""
    }

    private fun extractExtensionFromQuery(uri: Uri?): String {
        if (uri == null) return ""
        for (key in EXT_QUERY_CANDIDATES) {
            val value = safeQueryParam(uri, key) ?: continue
            val candidate = if (key == "response-content-disposition") {
                parseContentDispositionFilename(value)
            } else {
                value
            } ?: continue
            val ext = extractExtensionFromPath(candidate.lowercase(Locale.US))
            if (ext.isNotEmpty()) return ext
        }
        return ""
    }

    private fun extractQueryMimeHint(uri: Uri?, lowerUrl: String): String? {
        val direct = safeQueryParam(uri, "mime")
            ?: safeQueryParam(uri, "content-type")
            ?: safeQueryParam(uri, "response-content-type")
        if (!direct.isNullOrBlank()) {
            return safeUrlDecode(direct).substringBefore(";").trim().lowercase(Locale.US)
        }
        val match = QUERY_MIME_REGEX.find(lowerUrl)
        if (match != null) {
            return safeUrlDecode(match.groupValues[1]).substringBefore(";").trim().lowercase(Locale.US)
        }
        return null
    }

    private fun defaultMimeForCategory(category: SniffedMediaCategory): String {
        return when (category) {
            SniffedMediaCategory.VIDEO -> "video/mp4"
            SniffedMediaCategory.STREAM -> "application/vnd.apple.mpegurl"
            SniffedMediaCategory.AUDIO -> "audio/mpeg"
            SniffedMediaCategory.FILE -> "application/octet-stream"
        }
    }

    private fun findHeader(headers: Map<String, String>, key: String): String {
        return headers.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value.orEmpty()
    }

    private fun sanitizeFileName(raw: String): String {
        return raw
            .replace(ILLEGAL_FILENAME_CHARS_REGEX, "_")
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .trim('.')
    }

    private fun safeUrlDecode(raw: String): String {
        return try {
            URLDecoder.decode(raw, "UTF-8")
        } catch (_: Exception) {
            raw
        }
    }

    private fun safeParseUri(url: String): Uri? {
        return try {
            Uri.parse(url)
        } catch (_: Exception) {
            null
        }
    }

    private fun safeQueryParam(uri: Uri?, key: String): String? {
        if (uri == null) return null
        return try {
            uri.getQueryParameter(key)
        } catch (_: Exception) {
            null
        }
    }
}
