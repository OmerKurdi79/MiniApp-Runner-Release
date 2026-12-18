package com.example.player

import android.content.Intent
import android.net.Uri
import androidx.media3.common.MimeTypes
import org.json.JSONObject
import java.io.File

/**
 * Immutable playback request parsed from JS bridge arguments or Intent extras.
 * Kept isolated inside com.example.player so other modules never need player internals.
 */
data class VideoPlayerRequest(
    val url: String,
    val title: String = "",
    val subtitleUrl: String? = null,
    val subtitleLanguage: String = "und",
    val headers: Map<String, String> = emptyMap(),
    val startPositionMs: Long = 0L,
    val startInLandscape: Boolean = false
) {
    fun toUri(): Uri = normalizeMediaUri(url)

    fun subtitleUriOrNull(): Uri? {
        val raw = subtitleUrl?.trim().orEmpty()
        if (raw.isEmpty()) return null
        return normalizeMediaUri(raw)
    }

    fun inferSubtitleMimeType(): String {
        val clean = subtitleUrl?.substringBefore("?")?.substringBefore("#")?.lowercase().orEmpty()
        return when {
            clean.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            clean.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
            clean.endsWith(".ass") || clean.endsWith(".ssa") -> MimeTypes.TEXT_SSA
            clean.endsWith(".ttml") || clean.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
            else -> MimeTypes.APPLICATION_SUBRIP
        }
    }

    fun inferMediaMimeType(): String? {
        val clean = url.substringBefore("?").substringBefore("#").lowercase()
        return when {
            clean.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
            clean.endsWith(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    fun writeToIntent(intent: Intent) {
        intent.putExtra(EXTRA_URL, url)
        intent.putExtra(EXTRA_TITLE, title)
        if (!subtitleUrl.isNullOrBlank()) {
            intent.putExtra(EXTRA_SUBTITLE_URL, subtitleUrl)
        }
        intent.putExtra(EXTRA_SUBTITLE_LANG, subtitleLanguage)
        intent.putExtra(EXTRA_START_POS_MS, startPositionMs)
        intent.putExtra(EXTRA_LANDSCAPE, startInLandscape)
        if (headers.isNotEmpty()) {
            val json = JSONObject()
            headers.forEach { (k, v) -> json.put(k, v) }
            intent.putExtra(EXTRA_HEADERS_JSON, json.toString())
        }
    }

    companion object {
        const val EXTRA_URL = "extra_video_url"
        const val EXTRA_TITLE = "extra_video_title"
        const val EXTRA_SUBTITLE_URL = "extra_video_subtitle_url"
        const val EXTRA_SUBTITLE_LANG = "extra_video_subtitle_lang"
        const val EXTRA_HEADERS_JSON = "extra_video_headers_json"
        const val EXTRA_START_POS_MS = "extra_video_start_pos_ms"
        const val EXTRA_LANDSCAPE = "extra_video_landscape"

        fun fromIntent(intent: Intent): VideoPlayerRequest? {
            val rawUrl = intent.getStringExtra(EXTRA_URL)?.trim().orEmpty()
            if (rawUrl.isEmpty()) return null
            val title = intent.getStringExtra(EXTRA_TITLE)?.trim().orEmpty()
            val subtitleUrl = intent.getStringExtra(EXTRA_SUBTITLE_URL)?.trim()?.takeIf { it.isNotEmpty() }
            val subtitleLang = intent.getStringExtra(EXTRA_SUBTITLE_LANG)?.trim()?.takeIf { it.isNotEmpty() } ?: "und"
            val startPosMs = intent.getLongExtra(EXTRA_START_POS_MS, 0L).coerceAtLeast(0L)
            val landscape = intent.getBooleanExtra(EXTRA_LANDSCAPE, false)
            val headers = parseHeadersJson(intent.getStringExtra(EXTRA_HEADERS_JSON))
            return VideoPlayerRequest(
                url = rawUrl,
                title = title,
                subtitleUrl = subtitleUrl,
                subtitleLanguage = subtitleLang,
                headers = headers,
                startPositionMs = startPosMs,
                startInLandscape = landscape
            )
        }

        fun fromOptionsJson(url: String, optionsJson: String?): VideoPlayerRequest? {
            val cleanUrl = url.trim()
            if (cleanUrl.isEmpty()) return null
            val rawOpts = optionsJson?.trim().orEmpty()
            if (rawOpts.isEmpty()) {
                return VideoPlayerRequest(url = cleanUrl)
            }
            return try {
                val obj = JSONObject(rawOpts)
                val headers = parseHeadersObject(obj.optJSONObject("headers"))
                val startMs = when {
                    obj.has("startPositionMs") -> obj.optLong("startPositionMs", 0L)
                    obj.has("startPositionSec") -> (obj.optDouble("startPositionSec", 0.0) * 1000.0).toLong()
                    obj.has("positionMs") -> obj.optLong("positionMs", 0L)
                    else -> 0L
                }.coerceAtLeast(0L)

                VideoPlayerRequest(
                    url = cleanUrl,
                    title = obj.optString("title", "").trim(),
                    subtitleUrl = obj.optString("subtitleUrl", "")
                        .ifBlank { obj.optString("subtitle", "") }
                        .trim()
                        .takeIf { it.isNotEmpty() },
                    subtitleLanguage = obj.optString("subtitleLanguage", "und").ifBlank { "und" },
                    headers = headers,
                    startPositionMs = startMs,
                    startInLandscape = obj.optBoolean("landscape", false)
                )
            } catch (_: Exception) {
                // Treat non-JSON second parameter as plain title string
                VideoPlayerRequest(url = cleanUrl, title = rawOpts)
            }
        }

        fun parseHeadersJson(rawJson: String?): Map<String, String> {
            val text = rawJson?.trim().orEmpty()
            if (text.isEmpty()) return emptyMap()
            return try {
                parseHeadersObject(JSONObject(text))
            } catch (_: Exception) {
                emptyMap()
            }
        }

        private fun parseHeadersObject(obj: JSONObject?): Map<String, String> {
            if (obj == null) return emptyMap()
            val map = LinkedHashMap<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()?.trim().orEmpty()
                if (key.isNotEmpty()) {
                    val value = obj.optString(key, "")
                    if (value.isNotEmpty()) {
                        map[key] = value
                    }
                }
            }
            return map
        }

        private fun normalizeMediaUri(raw: String): Uri {
            val trimmed = raw.trim()
            return when {
                trimmed.startsWith("http://", ignoreCase = true) ||
                    trimmed.startsWith("https://", ignoreCase = true) ||
                    trimmed.startsWith("content://", ignoreCase = true) ||
                    trimmed.startsWith("file://", ignoreCase = true) ||
                    trimmed.startsWith("rtsp://", ignoreCase = true) ||
                    trimmed.startsWith("rtmp://", ignoreCase = true) -> Uri.parse(trimmed)
                trimmed.startsWith("/") -> Uri.fromFile(File(trimmed))
                else -> Uri.parse(trimmed)
            }
        }
    }
}
